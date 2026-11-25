#!/usr/bin/env python3
"""Faux service de connexion Microsoft et faux Microsoft Graph pour le test de sharepoint-backup-access.sh.

Usage : faux-graph.py <fichier du port> <journal> <fichier d'état JSON>
L'état est relu à chaque requête : {"login": "ok" | "refuse", "site": true | false, "grants": {id: [rôles]},
"denied": false}. Le journal reçoit une ligne par requête : MÉTHODE chemin [jeton correct ou non] corps.
"""
import json
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

PORT_FILE, JOURNAL, STATE = sys.argv[1:4]
TOKEN = 'jeton-secret-du-test-0123456789abcdef0123456789abcdef'
SITE_ID = 'contoso.sharepoint.com,s1,w1'
APP = 'client-essai'
polls = {'n': 0}


def state():
    return json.load(open(STATE, encoding='utf-8'))


def save(data):
    json.dump(data, open(STATE, 'w', encoding='utf-8'))


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def handle_any(self, method):
        length = int(self.headers.get('Content-Length') or 0)
        body = self.rfile.read(length).decode() if length else ''
        auth = self.headers.get('Authorization')
        path = self.path
        with open(JOURNAL, 'a', encoding='utf-8') as log:
            log.write(f"{method} {path} [{'jeton' if auth == 'Bearer ' + TOKEN else 'sans jeton' if auth is None else 'mauvais jeton'}] {body}\n")
        s = state()
        if path.endswith('/oauth2/v2.0/devicecode'):
            return self.reply(200, {'user_code': 'ABCD1234', 'device_code': 'code-appareil', 'interval': 5, 'expires_in': 900,
                                    'verification_uri': 'https://microsoft.com/devicelogin', 'message': 'x'})
        if path.endswith('/oauth2/v2.0/token'):
            polls['n'] += 1
            if 'device_code=code-appareil' not in body:
                return self.reply(400, {'error': 'invalid_grant', 'error_description': 'code inconnu'})
            if s.get('login') == 'refuse':
                return self.reply(400, {'error': 'authorization_declined', 'error_description': 'AADSTS70016: refus\r\nTrace ID: x'})
            if polls['n'] % 2 == 1:
                return self.reply(400, {'error': 'authorization_pending', 'error_description': 'en attente'})
            return self.reply(200, {'access_token': TOKEN, 'token_type': 'Bearer', 'expires_in': 3600})
        if auth != 'Bearer ' + TOKEN:
            return self.reply(401, {'error': {'code': 'InvalidAuthenticationToken', 'message': 'jeton absent'}})
        if s.get('denied'):
            return self.reply(403, {'error': {'code': 'accessDenied', 'message': 'Access denied'}})
        route = path.split('?')[0]
        if method == 'GET' and route == '/graph/sites/contoso.sharepoint.com:/sites/documents':
            if not s.get('site', True):
                return self.reply(404, {'error': {'code': 'itemNotFound', 'message': 'introuvable'}})
            return self.reply(200, {'id': SITE_ID, 'displayName': 'Documents', 'webUrl': 'https://contoso.sharepoint.com/sites/documents'})
        base = f'/graph/sites/{SITE_ID}/permissions'
        grants = s.get('grants', {})
        if method == 'GET' and route == base:
            # Comme le vrai Graph : la liste ne donne pas les rôles ; un autre client y figure aussi
            value = [{'id': 'autre', 'grantedToIdentitiesV2': [{'application': {'id': 'autre-client', 'displayName': 'Autre'}}]}]
            value += [{'id': gid, 'grantedToIdentities': [{'application': {'id': APP.upper(), 'displayName': 'Gestion Association'}}]} for gid in grants]
            return self.reply(200, {'value': value})
        if method == 'GET' and route.startswith(base + '/'):
            gid = route[len(base) + 1:]
            if gid not in grants:
                return self.reply(404, {'error': {'code': 'itemNotFound', 'message': 'introuvable'}})
            return self.reply(200, {'id': gid, 'roles': grants[gid]})
        if method == 'POST' and route == base:
            grants['nouveau'] = json.loads(body)['roles']
            s['grants'] = grants
            save(s)
            return self.reply(201, {'id': 'nouveau', 'roles': grants['nouveau']})
        if method == 'PATCH' and route.startswith(base + '/'):
            gid = route[len(base) + 1:]
            grants[gid] = json.loads(body)['roles']
            s['grants'] = grants
            save(s)
            return self.reply(200, {'id': gid, 'roles': grants[gid]})
        return self.reply(404, {'error': {'code': 'itemNotFound', 'message': 'route inconnue du faux Graph'}})

    def do_GET(self):
        self.handle_any('GET')

    def do_POST(self):
        self.handle_any('POST')

    def do_PATCH(self):
        self.handle_any('PATCH')


server = HTTPServer(('127.0.0.1', 0), Handler)
open(PORT_FILE, 'w').write(str(server.server_address[1]))
server.serve_forever()
