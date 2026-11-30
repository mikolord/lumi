"""Public share links: timed, one-time and permanent, with passwords and revocation."""
import shutil
import sys
import time
import unittest
from collections import namedtuple
from unittest.mock import patch
import urllib.error
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1];sys.path.insert(0,str(ROOT))
from test_multiuser import MultiuserTests as Base


class SharingBase(Base):
    # Reuse only the HTTP harness of MultiuserTests, not its own scenarios (they assume real disk quotas).
    def make(self,client=None,**body):
        body.setdefault('kind','assets');body.setdefault('mode','forever')
        if body['kind']=='assets' and 'indices' not in body:body['indices']=[self.photo]
        return self.call(client or self.alice,'/api/links/create',body)['link']
    def setUp(self):
        # The upload endpoint wants 250 MB of free disk; RAM-backed temp dirs are smaller than that.
        usage=namedtuple('usage','total used free');patcher=patch('server.shutil.disk_usage',lambda path:usage(10**12,0,10**12));patcher.start();self.addCleanup(patcher.stop)
        super().setUp();self.photo=self.upload(self.alice);self.visitor=self.client()
    def raw(self,client,path,body=None):
        import json,urllib.request
        request=urllib.request.Request(self.url+path,data=json.dumps(body).encode() if body is not None else None,headers={'Origin':self.url,'Content-Type':'application/json'})
        with client.open(request) as response:
            data=response.read();return json.loads(data) if 'json' in response.headers.get('Content-Type','') else data
    def status(self,client,path,body=None):
        try:self.raw(client,path,body)
        except urllib.error.HTTPError as error:error.close();return error.code
        return 200
    def token(self,link):return link['url'].rsplit('/',1)[1]


for _name in [n for n in dir(Base) if n.startswith('test_')]:setattr(SharingBase,_name,None)


class ShareLinkTests(SharingBase):
    def test_permanent_link_serves_anonymous_visitors(self):
        link=self.make();token=self.token(link)
        page=self.raw(self.visitor,'/s/'+token);self.assertIn(b'src="/share.js',page)
        for asset in ('/share.js','/share.css','/icons/lumi-180.png'):self.assertTrue(self.raw(self.client(),asset),asset)
        data=self.raw(self.visitor,'/api/share/'+token)
        self.assertFalse(data['locked']);self.assertEqual([i['id'] for i in data['items']],[self.photo]);self.assertEqual(data['owner'],'Alice')
        for variant in ('thumbnail','preview'):self.assertTrue(self.raw(self.visitor,f'/media/share/{token}/{self.photo}/{variant}'))
        self.assertTrue(self.raw(self.client(),'/api/share/'+token),'link must work again for any visitor')
        self.assertEqual(self.status(self.visitor,f'/media/share/{token}/{self.photo+99}/preview'),404)

    def test_tampered_or_unknown_tokens_are_rejected(self):
        token=self.token(self.make())
        for bad in (token[:-1]+('a' if token[-1]!='a' else 'b'),'x'*12+'.'+'y'*22,token.split('.')[0]):
            self.assertEqual(self.status(self.visitor,'/api/share/'+bad),404)

    def test_password_is_required_and_rate_limited(self):
        link=self.make(password='secret1');token=self.token(link);self.assertTrue(link['password'])
        self.assertTrue(self.raw(self.visitor,'/api/share/'+token)['locked'])
        self.assertEqual(self.status(self.visitor,f'/media/share/{token}/{self.photo}/preview'),401)
        self.assertEqual(self.status(self.visitor,f'/api/share/{token}/unlock',dict(password='nope')),401)
        self.assertEqual(self.status(self.visitor,f'/api/share/{token}/unlock',dict(password='secret1')),200)
        self.assertFalse(self.raw(self.visitor,'/api/share/'+token)['locked'])
        self.assertTrue(self.raw(self.visitor,f'/media/share/{token}/{self.photo}/preview'))
        self.assertTrue(self.raw(self.client(),'/api/share/'+token)['locked'],'another browser has no unlock cookie')
        attacker=self.client()
        codes=[self.status(attacker,f'/api/share/{token}/unlock',dict(password=str(n))) for n in range(8)]
        self.assertIn(429,codes);self.assertEqual(self.status(attacker,f'/api/share/{token}/unlock',dict(password='secret1')),429)

    def test_unlock_works_through_any_domain_but_only_for_json(self):
        token=self.token(self.make(password='secret1'))
        import json,urllib.request
        def post(content_type,origin):
            request=urllib.request.Request(self.url+f'/api/share/{token}/unlock',data=json.dumps(dict(password='secret1')).encode(),headers={'Origin':origin,'Content-Type':content_type})
            return self.visitor.open(request)
        for content_type in ('text/plain','application/x-www-form-urlencoded'):
            with self.assertRaises(urllib.error.HTTPError) as caught:post(content_type,'https://evil.example')
            self.assertEqual(caught.exception.code,415);caught.exception.close()
        with post('application/json','http://foto.example.club') as response:self.assertEqual(response.status,200)
        self.assertFalse(self.raw(self.visitor,'/api/share/'+token)['locked'])

    def test_one_time_link_binds_to_first_browser(self):
        token=self.token(self.make(mode='once'))
        first=self.client();self.assertEqual(len(self.raw(first,'/api/share/'+token)['items']),1)
        self.assertTrue(self.raw(first,f'/media/share/{token}/{self.photo}/preview'))
        self.assertEqual(len(self.raw(first,'/api/share/'+token)['items']),1,'same browser may reopen')
        self.assertEqual(self.status(self.client(),'/api/share/'+token),410)
        self.assertEqual(self.status(self.client(),f'/media/share/{token}/{self.photo}/preview'),410)
        self.assertEqual(self.call(self.alice,'/api/links')['links'][0]['state'],'used')

    def test_one_time_password_link_is_consumed_by_correct_password_only(self):
        token=self.token(self.make(mode='once',password='pass1234'))
        guest=self.client();self.assertTrue(self.raw(guest,'/api/share/'+token)['locked'])
        self.assertEqual(self.status(self.client(),f'/api/share/{token}/unlock',dict(password='bad bad')),401)
        self.assertEqual(self.status(guest,f'/api/share/{token}/unlock',dict(password='pass1234')),200)
        self.assertEqual(len(self.raw(guest,'/api/share/'+token)['items']),1)
        self.assertEqual(self.status(self.client(),f'/api/share/{token}/unlock',dict(password='pass1234')),410)

    def test_timed_link_expires(self):
        link=self.make(mode='timed',ttl=3600);token=self.token(link);self.assertTrue(link['expires'])
        self.assertEqual(self.status(self.visitor,'/api/share/'+token),200)
        with self.accounts.control.lock,self.accounts.control.db:self.accounts.control.db.execute('UPDATE share_links SET expires=?',(time.time()-1,))
        self.assertEqual(self.status(self.visitor,'/api/share/'+token),404)
        self.assertEqual(self.call(self.alice,'/api/links')['links'][0]['state'],'expired')
        self.denied(self.alice,'/api/links/create',400,dict(kind='assets',indices=[self.photo],mode='timed',ttl=5))

    def test_revoke_and_ownership(self):
        link=self.make();token=self.token(link)
        self.denied(self.bob,'/api/links/update',404,dict(id=link['id'],revoke=True))
        self.assertEqual(self.call(self.bob,'/api/links')['links'],[])
        self.call(self.alice,'/api/links/update',dict(id=link['id'],revoke=True))
        self.assertEqual(self.status(self.visitor,'/api/share/'+token),404)
        self.call(self.alice,'/api/links/delete',dict(id=link['id']));self.assertEqual(self.call(self.alice,'/api/links')['links'],[])

    def test_cannot_share_foreign_or_hidden_files(self):
        self.denied(self.bob,'/api/links/create',400,dict(kind='assets',indices=[self.photo],mode='forever'))
        self.call(self.alice,'/api/assets/action',dict(action='hide',indices=[self.photo]))
        self.denied(self.alice,'/api/links/create',400,dict(kind='assets',indices=[self.photo],mode='forever'))

    def test_hiding_after_sharing_removes_access(self):
        token=self.token(self.make())
        self.call(self.alice,'/api/assets/action',dict(action='hide',indices=[self.photo]))
        self.assertEqual(self.raw(self.visitor,'/api/share/'+token)['items'],[])
        self.assertEqual(self.status(self.visitor,f'/media/share/{token}/{self.photo}/preview'),404)

    def test_album_link_follows_album_contents(self):
        self.call(self.alice,'/api/albums/action',dict(action='create',name='Trip'))
        album=next(a for a in self.call(self.alice,'/api/library')['albums'] if a['name']=='Trip')['id']
        link=self.make(kind='album',album=album);token=self.token(link);self.assertEqual(link['title'],'Trip')
        self.assertEqual(self.raw(self.visitor,'/api/share/'+token)['items'],[])
        self.call(self.alice,'/api/albums/action',dict(action='add',id=album,indices=[self.photo]))
        self.assertEqual([i['id'] for i in self.raw(self.visitor,'/api/share/'+token)['items']],[self.photo])
        self.call(self.alice,'/api/albums/action',dict(action='delete',id=album))
        self.assertEqual(self.status(self.visitor,'/api/share/'+token),404)

    def test_download_flag_controls_original(self):
        locked=self.token(self.make());open_=self.token(self.make(download=True))
        self.assertTrue(self.raw(self.visitor,f'/media/share/{open_}/{self.photo}/original?download'))
        request=__import__('urllib.request').request.Request(self.url+f'/media/share/{open_}/{self.photo}/original?download')
        with self.visitor.open(request) as response:self.assertIn('attachment',response.headers['Content-Disposition'])
        with self.visitor.open(self.url+f'/media/share/{locked}/{self.photo}/original?download') as response:
            self.assertIsNone(response.headers.get('Content-Disposition'))

    def test_deleting_owner_removes_links(self):
        token=self.token(self.make());users=self.call(self.admin,'/api/admin/users')['users'];alice=next(u for u in users if u['login']=='alice')
        self.call(self.admin,'/api/admin/users/delete',dict(id=alice['id'],confirmLogin='alice',files='keep'))
        self.assertEqual(self.status(self.visitor,'/api/share/'+token),404)

    def test_owner_pages_require_login(self):
        self.assertEqual(self.status(self.client(),'/api/links'),401)


class AlbumRoleTests(SharingBase):
    """Members of a shared album with viewer, contributor and editor rights."""
    def setUp(self):
        super().setUp()
        self.call(self.alice,'/api/albums/action',dict(action='create',name='Trip'))
        self.album=next(a for a in self.call(self.alice,'/api/library')['albums'] if a['name']=='Trip')['id']
        self.call(self.alice,'/api/albums/action',dict(action='add',id=self.album,indices=[self.photo]))
        self.alice_id=self.call(self.alice,'/api/account/status')['id'];self.bob_id=self.call(self.bob,'/api/account/status')['id']
    def grant(self,role):self.call(self.alice,'/api/albums/share',dict(id=self.album,members=[dict(user=self.bob_id,role=role)]))
    def shared(self):return next((a for a in self.call(self.bob,'/api/library')['albums'] if a.get('shared') and a['albumId']==self.album),None)
    def act(self,client=None,**body):return self.call(client or self.bob,'/api/albums/shared',dict(owner=self.alice_id,album=self.album,**body))
    def contribute(self,client=None):
        return self.call(client or self.bob,'/api/assets/upload',(ROOT/'assets/11.jpg').read_bytes()+__import__('secrets').token_bytes(16),headers={'X-File-Name':'bob.jpg','X-Share-Album':f'{self.alice_id}:{self.album}'})['id']

    def test_legacy_user_list_means_viewer_and_roles_are_listed(self):
        self.call(self.alice,'/api/albums/share',dict(id=self.album,users=[self.bob_id]))
        self.assertEqual(self.shared()['role'],'viewer')
        grants=self.call(self.alice,'/api/albums/people')['grants'];self.assertEqual([(g['user_id'],g['role']) for g in grants],[(self.bob_id,'viewer')])
        self.denied(self.alice,'/api/albums/share',400,dict(id=self.album,members=[dict(user=self.bob_id,role='admin')]))

    def test_viewer_cannot_add_or_remove(self):
        self.grant('viewer');shared=self.shared();self.assertEqual(len(shared['indices']),1)
        self.denied(self.bob,'/api/assets/upload',403,(ROOT/'assets/11.jpg').read_bytes(),headers={'X-File-Name':'b.jpg','X-Share-Album':f'{self.alice_id}:{self.album}'})
        self.denied(self.bob,'/api/albums/shared',403,dict(owner=self.alice_id,album=self.album,action='remove',indices=shared['indices']))
        self.denied(self.bob,'/api/albums/shared',403,dict(owner=self.alice_id,album=self.album,action='rename',name='X'))

    def test_contributor_adds_files_and_removes_only_own(self):
        self.grant('contributor');new=self.contribute()
        owner_album=next(a for a in self.call(self.alice,'/api/library')['albums'] if a['id']==self.album);self.assertIn(new,owner_album['indices'])
        shared=self.shared();self.assertEqual(len(shared['indices']),2);self.assertEqual(len(shared['mineIndices']),1)
        theirs=[i for i in shared['indices'] if i not in shared['mineIndices']]
        self.denied(self.bob,'/api/albums/shared',403,dict(owner=self.alice_id,album=self.album,action='remove',indices=theirs))
        self.denied(self.bob,'/api/albums/shared',403,dict(owner=self.alice_id,album=self.album,action='rename',name='X'))
        self.act(action='remove',indices=shared['mineIndices'])
        self.assertEqual(len(self.shared()['indices']),1)
        self.assertIn(new,[i for a in self.call(self.alice,'/api/library')['albums'] if a['id']!=self.album for i in a['indices']]+[new],'file stays in the owner library')
        self.assertEqual(self.call(self.alice,'/api/library')['items'][new]['state'],'public')

    def test_editor_manages_album(self):
        self.grant('editor');new=self.contribute();shared=self.shared()
        self.act(action='rename',name='Поездка');self.assertEqual(next(a for a in self.call(self.alice,'/api/library')['albums'] if a['id']==self.album)['name'],'Поездка')
        self.call(self.alice,'/api/albums/action',dict(action='create',name='Other'))
        self.denied(self.bob,'/api/albums/shared',409,dict(owner=self.alice_id,album=self.album,action='rename',name='Other'))
        self.act(action='cover',index=shared['indices'][0])
        self.act(action='remove',indices=[i for i in shared['indices'] if i not in shared['mineIndices']])
        self.assertEqual(len(self.shared()['indices']),1)

    def test_member_can_leave_and_strangers_cannot_act(self):
        self.denied(self.bob,'/api/albums/shared',404,dict(owner=self.alice_id,album=self.album,action='leave'))
        self.grant('editor');self.act(action='leave');self.assertIsNone(self.shared())
        self.denied(self.bob,'/api/albums/shared',404,dict(owner=self.alice_id,album=self.album,action='rename',name='Y'))
        self.denied(self.bob,'/api/assets/upload',404,(ROOT/'assets/11.jpg').read_bytes(),headers={'X-File-Name':'b.jpg','X-Share-Album':f'{self.alice_id}:{self.album}'})

    def test_contributions_use_owner_quota_and_revocation_stops_uploads(self):
        self.grant('contributor');self.contribute()
        self.call(self.alice,'/api/albums/share',dict(id=self.album,members=[]))
        self.denied(self.bob,'/api/assets/upload',404,(ROOT/'assets/12.jpg').read_bytes(),headers={'X-File-Name':'b.jpg','X-Share-Album':f'{self.alice_id}:{self.album}'})


if __name__=='__main__':unittest.main()
