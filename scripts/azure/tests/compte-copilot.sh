#!/usr/bin/env bash
# bash scripts/azure/tests/compte-copilot.sh : aucun accès à Microsoft ni aux réglages du poste.
set -u
. "$(dirname "$0")/commun.sh"
export TENANT=00000000-0000-0000-0000-000000000000 ABONNEMENT=11111111-1111-1111-1111-111111111111
export UTILISATEUR=22222222-2222-2222-2222-222222222222 ETAT="$TMP"
export GROUPE="/subscriptions/$ABONNEMENT/resourceGroups/rg-essai"
fichier_env avec-dev
cat >> "$ORG_ENV_FILE" <<ENV
ORG_ENTRA_TENANT_ID=$TENANT
ORG_TENANT_DOMAIN=association.example
AZURE_SUBSCRIPTION_ID=$ABONNEMENT
ENV

cat > "$TMP/bin/az" <<'PY'
#!/usr/bin/env python3
import json, os, pathlib, sys

args = sys.argv[1:]
env = os.environ
base = pathlib.Path(env['ETAT'])
compte = base / 'utilisateur'
with open(env['ORG_FAUX_AZ_JOURNAL'], 'a') as journal:
    print(*args, file=journal)

def option(nom):
    return args[args.index(nom) + 1]

def reponse(valeur):
    print(json.dumps(valeur))

if args[:2] == ['account', 'show']:
    if '--query' in args:
        print(env.get('AUTRE_TENANT', env['TENANT']) if option('--query') == 'tenantId' else env.get('AUTRE_ABO', env['ABONNEMENT']))
elif args[:3] == ['ad', 'user', 'list']:
    assert option('--upn') == 'copilot@association.example'
    if env.get('ERREUR_LECTURE'):
        sys.exit(1)
    if compte.exists():
        print(env['UTILISATEUR'])
elif args[:3] == ['ad', 'user', 'create']:
    assert option('--user-principal-name') == 'copilot@association.example'
    assert option('--force-change-password-next-sign-in') == 'true'
    assert option('--password') == '@-' and sys.stdin.read().rstrip('\n') == 'Temporaire-test-42!'
    assert not compte.exists()
    compte.touch()
    print(env['UTILISATEUR'])
elif args[:2] == ['rest', '--method']:
    assert option('--method') == 'get' and '/users/' + env['UTILISATEUR'] + '?' in option('--url')
    reponse(dict(id=env['UTILISATEUR'], userPrincipalName=env.get('AUTRE_UPN', 'copilot@association.example'),
                  accountEnabled=True, userType='Member'))
elif args[:2] == ['resource', 'show']:
    if env.get('ABSENTE') == option('--ids').split('/')[-1]:
        sys.exit(1)
    reponse({'id': option('--ids')})
elif args[:2] == ['role', 'definition']:
    if args[2] == 'create':
        definition = json.loads(option('--role-definition'))
        assert definition['AssignableScopes'] == [env['GROUPE']]
        actions = definition['Actions']
        assert not definition.get('DataActions')
        if actions[0].startswith('Microsoft.ContainerRegistry/'):
            assert set(actions) == {'Microsoft.ContainerRegistry/registries/' + a for a in
                                    ['read', 'listBuildSourceUploadUrl/action', 'scheduleRun/action', 'runs/read']}
            numero = '3'
        else:
            assert set(actions) == {'Microsoft.App/containerApps/' + a for a in ['read', 'write', 'revisions/read']}
            numero = '4'
        role = dict(name=numero*8+'-0000-0000-0000-000000000000', roleName=definition['Name'],
                    roleType='CustomRole', assignableScopes=[env['GROUPE']],
                    permissions=[dict(actions=actions, notActions=[], dataActions=[], notDataActions=[])])
        (base / role['roleName']).write_text(json.dumps(role))
        reponse(role)
    else:
        assert args[2] == 'list' and option('--scope') == env['GROUPE']
        fichier = base / option('--name')
        roles = [json.loads(fichier.read_text())] if fichier.exists() else []
        if roles and env.get('ROLE_LARGE'):
            roles[0]['permissions'][0]['dataActions'] = ['*']
        reponse(roles)
elif args[:2] == ['role', 'assignment']:
    cible = option('--scope')
    assert option('--assignee-object-id') == env['UTILISATEUR']
    fichier = base / ('attribution-' + cible.split('/')[-1])
    if args[2] == 'create':
        assert option('--assignee-principal-type') == 'User'
        assert not fichier.exists()
        role = option('--role')
        autorisees = {'Microsoft.ContainerRegistry/registries/acressai': '3',
                      'Microsoft.App/containerApps/' + env['FAUX_APP_DEV']: '4',
                      'Microsoft.App/containerApps/' + env['FAUX_APP_PROD']: '4'}
        assert cible in {env['GROUPE'] + '/providers/' + nom for nom, n in autorisees.items() if role.startswith(n*8)}
        fichier.write_text(json.dumps(dict(principalId=env['UTILISATEUR'], scope=cible,
                                           roleDefinitionId='/subscriptions/' + env['ABONNEMENT'] + '/providers/Microsoft.Authorization/roleDefinitions/' + role)))
        reponse(None if env.get('REPONSE_VIDE') else json.loads(fichier.read_text()))
    else:
        assert args[2] == 'list'
        droits = [json.loads(fichier.read_text())] if fichier.exists() else []
        if env.get('DROIT_GROUPE') and '--include-groups' in args and '--include-inherited' in args:
            droits.append(dict(principalId=env['TENANT'], scope=env['GROUPE'], roleDefinitionId='autre'))
        reponse(droits)
else:
    sys.exit('Appel inattendu')
PY

essai() { lance compte-copilot.sh "$@"; }
refus() {
  essai "$@"
  verifie "$* : refus avant écriture" test "$CODE" != 0
  verifie "aucune écriture" sans_ecriture
}
REPONSE=$'oui\nTemporaire-test-42!\nTemporaire-test-42!'
essai compte
verifie "aperçu du compte" test "$CODE" = 0
verifie "aucune création par défaut" sans_ecriture
AUTRE_TENANT="$ABONNEMENT" refus compte --appliquer
ERREUR_LECTURE=1 refus compte --appliquer
REPONSE=non refus compte --appliquer
essai compte --appliquer
verifie "création avec changement obligatoire du mot de passe" test "$CODE" = 0
verifie "identifiant à conserver" sortie_contient "$UTILISATEUR"
verifie "mot de passe absent des arguments" journal_sans 'Temporaire-test-42!'
verifie "mot de passe absent de la sortie" test "${SORTIE#*Temporaire-test-42!}" = "$SORTIE"
verifie "aucun droit à la création" journal_sans 'role '
essai compte --appliquer
verifie "un compte existant n'est pas modifié" sans_ecriture

REPONSE=MFA
essai droits "$UTILISATEUR"
verifie "aperçu des trois ressources" test "$CODE" = 0
verifie "aucune attribution par défaut" sans_ecriture
AUTRE_ABO="$TENANT" refus droits "$UTILISATEUR" --appliquer
AUTRE_UPN=autre@association.example refus droits "$UTILISATEUR" --appliquer
ABSENTE="$FAUX_APP_PROD" refus droits "$UTILISATEUR" --appliquer
REPONSE=oui refus droits "$UTILISATEUR" --appliquer
DROIT_GROUPE=1 refus droits "$UTILISATEUR" --appliquer
essai droits "$UTILISATEUR" --appliquer
verifie "attributions après confirmation MFA" test "$CODE" = 0
verifie "deux rôles minimaux" test "$(grep -c '^role definition create ' "$JOURNAL")" = 2
verifie "uniquement le registre et les deux applications" test "$(grep -c '^role assignment create ' "$JOURNAL")" = 3
essai droits "$UTILISATEUR" --appliquer
verifie "relance réussie" test "$CODE" = 0
verifie "aucune écriture en double" sans_ecriture
rm -f "$TMP/attribution-$FAUX_APP_PROD"
ROLE_LARGE=1 refus droits "$UTILISATEUR" --appliquer
essai droits "$UTILISATEUR" --appliquer
verifie "reprise après interruption" test "$CODE" = 0
verifie "seule l'attribution manquante est créée" test "$(ecritures | wc -l)" = 1
rm -f "$TMP/attribution-$FAUX_APP_DEV" "$TMP/attribution-$FAUX_APP_PROD"
REPONSE_VIDE=1 essai droits "$UTILISATEUR" --appliquer
verifie "attribution en dev non confirmée : échec" test "$CODE" != 0
verifie "pas de passage en production après une réponse vide" test ! -e "$TMP/attribution-$FAUX_APP_PROD"
bilan
