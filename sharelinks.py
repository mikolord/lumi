"""Public share links: timed, one-time and permanent, optionally password protected.

A link token is ``<id>.<signature>``: the signature is an HMAC of the id made with a
server secret, so a leaked database never reveals working links and a guessed id is useless.
"""
import base64
import hashlib
import hmac
import json
import secrets
import threading
import time
from io import BytesIO

from vault import VaultError, b64, unb64

GONE = 'Ссылка недействительна или срок её действия истёк.'
MAX_TTL = 366 * 86400
COOKIE_SECONDS = 12 * 3600
THUMB_SIZE = 480


def _b64url(raw):
    return base64.urlsafe_b64encode(raw).decode().rstrip('=')


class ShareLinks:
    thumbnails = threading.BoundedSemaphore(2)

    def __init__(self, accounts):
        self.accounts = accounts
        self.control = accounts.control
        with self.control.lock, self.control.db:
            self.control.db.execute('''CREATE TABLE IF NOT EXISTS share_links(
                id TEXT PRIMARY KEY,owner_id TEXT NOT NULL,kind TEXT NOT NULL,target TEXT NOT NULL,title TEXT NOT NULL DEFAULT '',
                mode TEXT NOT NULL,expires REAL,password_salt TEXT,password_hash TEXT,download INTEGER NOT NULL DEFAULT 0,
                created REAL NOT NULL,revoked INTEGER NOT NULL DEFAULT 0,claim TEXT,views INTEGER NOT NULL DEFAULT 0,last REAL)''')
            self.control.db.execute('CREATE INDEX IF NOT EXISTS share_links_owner ON share_links(owner_id)')

    # ---- tokens and cookies -------------------------------------------------
    def _secret(self):
        return unb64(self.control._setting('csrf_secret'))

    def _sign(self, *parts):
        return _b64url(hmac.new(self._secret(), '|'.join(str(p) for p in parts).encode(), hashlib.sha256).digest())[:22]

    def token(self, link_id):
        return f'{link_id}.{self._sign("share", link_id)}'

    def parse(self, token):
        link_id, _, signature = (token or '').partition('.')
        if not link_id.isascii() or not 8 <= len(link_id) <= 32 or not hmac.compare_digest(signature, self._sign('share', link_id)):
            raise VaultError(GONE, 404)
        return link_id

    def _fingerprint(self, row):
        return (row['password_hash'] or '')[:12]

    def _cookie_value(self, row, claim, expires):
        return f'{int(expires)}.{claim}.{self._sign("access", row["id"], int(expires), claim, self._fingerprint(row))}'

    @staticmethod
    def cookie_name(link_id):
        return 'lumi_share_' + link_id

    def _cookie_ok(self, row, value):
        try:
            expires, claim, signature = (value or '').split('.')
            if float(expires) < time.time() or not hmac.compare_digest(signature, self._sign('access', row['id'], int(expires), claim, self._fingerprint(row))):
                return None
            return claim
        except ValueError:
            return None

    # ---- owner side ---------------------------------------------------------
    def _owner(self, token):
        return self.accounts.require(token)

    def _public(self, row):
        now = time.time()
        if row['revoked']:
            state = 'revoked'
        elif row['expires'] and row['expires'] < now:
            state = 'expired'
        elif row['mode'] == 'once' and row['claim']:
            state = 'used'
        else:
            state = 'active'
        target = json.loads(row['target']) if row['kind'] == 'assets' else None
        return dict(id=row['id'], kind=row['kind'], title=row['title'], mode=row['mode'], expires=row['expires'], download=bool(row['download']),
                    password=bool(row['password_hash']), created=row['created'], views=row['views'], last=row['last'], state=state,
                    count=len(target) if target is not None else None, album=row['target'] if row['kind'] == 'album' else None,
                    url='/s/' + self.token(row['id']))

    def list(self, token):
        owner = self._owner(token)
        with self.control.lock:
            rows = self.control.db.execute('SELECT * FROM share_links WHERE owner_id=? ORDER BY created DESC', (owner['id'],)).fetchall()
        return dict(links=[self._public(r) for r in rows])

    @staticmethod
    def _password(value):
        if value in (None, ''):
            return None, None
        if not isinstance(value, str) or not 4 <= len(value) <= 256:
            raise VaultError('Пароль ссылки: от 4 до 256 символов.')
        salt = secrets.token_bytes(16)
        return b64(salt), b64(hashlib.pbkdf2_hmac('sha256', value.encode(), salt, 200000))

    def create(self, token, body):
        owner = self._owner(token)
        library, _ = self.accounts.library(owner)
        kind, mode = body.get('kind'), body.get('mode')
        if mode not in ('forever', 'timed', 'once'):
            raise VaultError('Выбери тип ссылки.')
        title = body.get('title') or ''
        if not isinstance(title, str) or len(title) > 80:
            raise VaultError('Название — до 80 символов.')
        if kind == 'album':
            album_id = body.get('album')
            with library.lock:
                album = library.db.execute('SELECT name FROM albums WHERE id=?', (album_id,)).fetchone() if isinstance(album_id, str) else None
            if not album:
                raise VaultError('Альбом не найден.', 404)
            target, title = album_id, title.strip() or album['name']
        elif kind == 'assets':
            indices = body.get('indices')
            if not isinstance(indices, list) or not 1 <= len(indices) <= 500 or any(type(i) is not int for i in indices):
                raise VaultError('Выбери от 1 до 500 файлов.')
            indices = sorted(set(indices))
            with library.lock:
                found = [r[0] for r in library.db.execute(f"SELECT id FROM assets WHERE state='public' AND id IN ({','.join('?' * len(indices))})", indices)]
            if len(found) != len(indices):
                raise VaultError('Некоторые файлы недоступны для ссылки (скрытые или удалённые).')
            target, title = json.dumps(indices), title.strip() or ('Фото и видео' if len(indices) > 1 else 'Файл')
        else:
            raise VaultError('Неверный тип объекта.')
        expires = None
        if mode == 'timed':
            ttl = body.get('ttl')
            if type(ttl) is not int or not 300 <= ttl <= MAX_TTL:
                raise VaultError('Срок ссылки: от 5 минут до года.')
            expires = time.time() + ttl
        salt, digest = self._password(body.get('password'))
        link_id = secrets.token_urlsafe(9).replace('_', 'x').replace('-', 'y')
        with self.control.lock, self.control.db:
            self.control.db.execute('INSERT INTO share_links(id,owner_id,kind,target,title,mode,expires,password_salt,password_hash,download,created) VALUES(?,?,?,?,?,?,?,?,?,?,?)',
                                    (link_id, owner['id'], kind, target, title, mode, expires, salt, digest, 1 if body.get('download') else 0, time.time()))
            row = self.control.db.execute('SELECT * FROM share_links WHERE id=?', (link_id,)).fetchone()
        return dict(link=self._public(row))

    def update(self, token, body):
        owner = self._owner(token)
        with self.control.lock, self.control.db:
            row = self.control.db.execute('SELECT * FROM share_links WHERE id=? AND owner_id=?', (body.get('id'), owner['id'])).fetchone()
            if not row:
                raise VaultError('Ссылка не найдена.', 404)
            if body.get('revoke'):
                self.control.db.execute('UPDATE share_links SET revoked=1 WHERE id=?', (row['id'],))
            else:
                if 'download' in body:
                    self.control.db.execute('UPDATE share_links SET download=? WHERE id=?', (1 if body['download'] else 0, row['id']))
                if 'password' in body:
                    salt, digest = self._password(body['password'])
                    self.control.db.execute('UPDATE share_links SET password_salt=?,password_hash=? WHERE id=?', (salt, digest, row['id']))
                if body.get('ttl') is not None:
                    ttl = body['ttl']
                    if type(ttl) is not int or not 300 <= ttl <= MAX_TTL:
                        raise VaultError('Срок ссылки: от 5 минут до года.')
                    self.control.db.execute("UPDATE share_links SET expires=?,mode=CASE WHEN mode='forever' THEN 'timed' ELSE mode END WHERE id=?", (time.time() + ttl, row['id']))
            row = self.control.db.execute('SELECT * FROM share_links WHERE id=?', (row['id'],)).fetchone()
        return dict(link=self._public(row))

    def delete(self, token, body):
        owner = self._owner(token)
        with self.control.lock, self.control.db:
            self.control.db.execute('DELETE FROM share_links WHERE id=? AND owner_id=?', (body.get('id'), owner['id']))
        return dict(ok=True)

    def purge_owner(self, owner_id):
        self.control.db.execute('DELETE FROM share_links WHERE owner_id=?', (owner_id,))

    # ---- visitor side -------------------------------------------------------
    def _row(self, link_token):
        link_id = self.parse(link_token)
        with self.control.lock:
            row = self.control.db.execute('SELECT * FROM share_links WHERE id=?', (link_id,)).fetchone()
            owner = self.control.db.execute('SELECT * FROM users WHERE id=?', (row['owner_id'],)).fetchone() if row else None
        if not row or not owner or owner['disabled'] or row['revoked'] or (row['expires'] and row['expires'] < time.time()):
            raise VaultError(GONE, 404)
        return row, dict(owner)

    def _claim(self, row):
        """Atomically bind a one-time link to the first visitor; returns the claim id or None if already taken."""
        claim = secrets.token_urlsafe(16)
        with self.control.lock, self.control.db:
            done = self.control.db.execute('UPDATE share_links SET claim=? WHERE id=? AND claim IS NULL', (hashlib.sha256(claim.encode()).hexdigest(), row['id'])).rowcount
        return claim if done else None

    def _cookie_expiry(self, row):
        until = time.time() + COOKIE_SECONDS
        return min(until, row['expires']) if row['expires'] else until

    def open(self, link_token, cookie, claim_first=True):
        """Return (state, row, owner, set_cookie). state is 'ok' or 'password'."""
        row, owner = self._row(link_token)
        claim = self._cookie_ok(row, cookie)
        if row['mode'] == 'once':
            stored = row['claim']
            if stored:
                if not claim or not hmac.compare_digest(hashlib.sha256(claim.encode()).hexdigest(), stored):
                    raise VaultError('Эта разовая ссылка уже была открыта.', 410)
                return 'ok', row, owner, None
            if row['password_hash']:
                return 'password', row, owner, None
            if not claim_first:
                raise VaultError(GONE, 404)
            claim = self._claim(row)
            if not claim:
                raise VaultError('Эта разовая ссылка уже была открыта.', 410)
            return 'ok', row, owner, self._cookie_value(row, claim, self._cookie_expiry(row))
        if row['password_hash'] and not claim:
            return 'password', row, owner, None
        return 'ok', row, owner, None

    def unlock(self, link_token, password, address):
        row, owner = self._row(link_token)
        if not row['password_hash']:
            raise VaultError('Для этой ссылки пароль не нужен.')
        key = f'share:{row["id"]}:{address}'
        with self.control.lock, self.control.db:
            attempt = self.control.db.execute('SELECT failures,blocked FROM login_attempts WHERE key=?', (key,)).fetchone()
            failures, blocked = (attempt[0], attempt[1]) if attempt else (0, 0)
            if blocked > time.time():
                raise VaultError(f'Слишком много попыток. Попробуй через {int(blocked - time.time()) + 1} сек.', 429)
            password = password if isinstance(password, str) else ''
            candidate = hashlib.pbkdf2_hmac('sha256', password[:256].encode(), unb64(row['password_salt']), 200000)
            if not hmac.compare_digest(candidate, unb64(row['password_hash'])):
                failures += 1
                delay = min(900, 15 * 2 ** min(6, (failures - 3) // 3)) if failures >= 3 else 0
                self.control.db.execute('INSERT OR REPLACE INTO login_attempts VALUES(?,?,?)', (key, failures, time.time() + delay))
                self.control.db.commit()
                raise VaultError('Неверный пароль.', 401)
            self.control.db.execute('DELETE FROM login_attempts WHERE key=?', (key,))
        if row['mode'] == 'once':
            if row['claim']:
                raise VaultError('Эта разовая ссылка уже была открыта.', 410)
            claim = self._claim(row)
            if not claim:
                raise VaultError('Эта разовая ссылка уже была открыта.', 410)
        else:
            claim = secrets.token_urlsafe(8)
        return self._cookie_value(row, claim, self._cookie_expiry(row))

    def _items(self, row, owner):
        library, _ = self.accounts.library(owner)
        with library.lock:
            if row['kind'] == 'album':
                album = library.db.execute('SELECT * FROM albums WHERE id=?', (row['target'],)).fetchone()
                if not album:
                    raise VaultError(GONE, 404)
                rows = library.db.execute("SELECT a.id,a.kind FROM assets a JOIN album_items i ON a.id=i.asset_id WHERE i.album_id=? AND a.state='public' ORDER BY a.id", (row['target'],)).fetchall()
            else:
                ids = json.loads(row['target'])
                rows = library.db.execute(f"SELECT id,kind FROM assets WHERE state='public' AND id IN ({','.join('?' * len(ids))}) ORDER BY id", ids).fetchall()
        return library, [dict(id=r['id'], kind=r['kind']) for r in rows]

    def view(self, link_token, cookie):
        state, row, owner, set_cookie = self.open(link_token, cookie)
        info = dict(title=row['title'], owner=owner['name'], kind=row['kind'], mode=row['mode'], expires=row['expires'], download=bool(row['download']))
        if state == 'password':
            return dict(info, locked=True), None
        _, items = self._items(row, owner)
        with self.control.lock, self.control.db:
            self.control.db.execute('UPDATE share_links SET views=views+1,last=? WHERE id=?', (time.time(), row['id']))
        return dict(info, locked=False, items=items), set_cookie

    def media(self, link_token, cookie, index, variant):
        state, row, owner, _ = self.open(link_token, cookie, claim_first=False)
        if state != 'ok':
            raise VaultError('Нужен пароль.', 401)
        library, items = self._items(row, owner)
        found = next((i for i in items if i['id'] == index), None)
        if not found:
            raise VaultError('Файл не найден.', 404)
        if variant == 'original' and found['kind'] == 'photo' and not row['download']:
            variant = 'preview'
        path = library.media_path(index, variant != 'original', '')
        return path, found, row

    def thumbnail(self, path, index, owner_dir):
        """Return JPEG bytes for the grid, cached on disk next to the owner's library."""
        from PIL import Image, ImageOps
        stat = path.stat()
        cache = owner_dir / 'share-thumbs'
        cache.mkdir(exist_ok=True)
        name = cache / hashlib.sha256(f'{index}|{path.name}|{stat.st_size}|{stat.st_mtime_ns}|{THUMB_SIZE}'.encode()).hexdigest()
        if name.is_file():
            return name.read_bytes()
        with self.thumbnails:
            with Image.open(path) as image:
                image = ImageOps.exif_transpose(image)
                image.thumbnail((THUMB_SIZE, THUMB_SIZE))
                output = BytesIO()
                image.convert('RGB').save(output, 'JPEG', quality=80, optimize=True)
        data = output.getvalue()
        tmp = name.with_suffix('.tmp')
        tmp.write_bytes(data)
        tmp.replace(name)
        return data
