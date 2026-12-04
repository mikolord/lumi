#!/usr/bin/env python3
"""Isolated real Lumi server for iOS UI tests. No production data or NAS access."""
from pathlib import Path
import functools
from http.server import ThreadingHTTPServer
import signal
import sys
import tempfile
ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT))
from vault import Vault
from users import Accounts
from server import Handler

def main():
    with tempfile.TemporaryDirectory(prefix='lumi-ios-qa-') as folder:
        control = Vault(ROOT, Path(folder), 'http://127.0.0.1:18798')
        accounts = Accounts(control, {})
        token = accounts.register(dict(name='iOS QA', login='iosqa', password='123456789012345'), local_setup=True)
        with control.lock, control.db:
            control._set('onboarding_done', '1')
            control._set('real_library', '1')
        class QAHandler(Handler):
            def log_message(self, fmt, *args):
                # Only request/status lines, never headers/cookies or credentials.
                print(fmt % args, flush=True)
        QAHandler.vault = control
        QAHandler.accounts = accounts
        server = ThreadingHTTPServer(('127.0.0.1', 18798), functools.partial(QAHandler, directory=str(ROOT)))
        print('Isolated iOS QA server ready: http://127.0.0.1:18798', flush=True)
        try: server.serve_forever()
        finally: server.server_close()
if __name__ == '__main__': main()
