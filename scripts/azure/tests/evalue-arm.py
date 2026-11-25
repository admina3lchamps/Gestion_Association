#!/usr/bin/env python3
"""Évalue un modèle ARM compilé par Bicep (infra/main.bicep, infra/dev-only.bicep), sans Azure : ce qu'un
provisionnement demanderait.

  evalue-arm.py ressources <main.json> [paramètre=valeur…]   toutes les ressources et sorties, en JSON trié
  evalue-arm.py env <prod|dev> <main.json> [paramètre=valeur…]   variables du conteneur, une par ligne (NOM=valeur ;
                                                                  NOM=@secret pour une référence à un secret)
  evalue-arm.py declare <modele.json> [paramètre=valeur…]    ressources DÉCLARÉES (celles qu'Azure écrirait), une par
                                                              ligne « type nom », modules compris (en retrait)
  evalue-arm.py dev <modele.json> [paramètre=valeur…]        ce que le modèle demande pour le dev, en JSON trié : sa
                                                              base, les ressources et les sorties du module dev-app
  evalue-arm.py parametres <modele.json>                     paramètres du modèle : « nom type défaut valeurs admises
                                                              longueur-minimale=N » (défaut « null » : obligatoire)

Les paramètres sont ceux que scripts/azure/deploy.sh passe à « az deployment sub create » (ou « group create »,
pour dev-only.bicep). Ce qui n'est connu que
d'Azure (reference(), uniqueString(), resourceId()…) reste sous forme de texte : deux modèles qui demandent la même
chose donnent le même résultat. Les déploiements imbriqués (modules Bicep) sont remplacés par leurs ressources.
Utilisé par infra-bicep.sh. N'évalue que les fonctions employées par infra/ : une fonction inconnue arrête le script.
"""
import json
import re
import sys

JETON = re.compile(r"\s*(?:(?P<texte>'(?:[^']|'')*')|(?P<nombre>-?\d+(?:\.\d+)?)|(?P<nom>[A-Za-z_][A-Za-z0-9_]*)|(?P<signe>[()\[\],.]))")


class Symbole(str):
    """Valeur connue d'Azure seulement, gardée sous forme de texte."""


def texte_de(valeur):
    return valeur if isinstance(valeur, Symbole) else json.dumps(valeur, ensure_ascii=False, sort_keys=True)


def jetons(expression):
    position, resultat = 0, []
    while position < len(expression):
        if expression[position:].strip() == '':
            break
        m = JETON.match(expression, position)
        if not m:
            raise ValueError(f'expression illisible : {expression[position:position + 40]}')
        position = m.end()
        resultat.append((m.lastgroup, m.group(m.lastgroup)))
    return resultat


class Analyse:
    """Expression ARM → arbre : ('texte', v), ('nombre', v), ('appel', nom, [arguments]), ('champ', base, nom), ('indice', base, i)."""

    def __init__(self, expression):
        self.jetons = jetons(expression)
        self.rang = 0

    def suivant(self):
        return self.jetons[self.rang] if self.rang < len(self.jetons) else (None, None)

    def avance(self, signe=None):
        genre, valeur = self.suivant()
        if signe is not None and valeur != signe:
            raise ValueError(f'« {signe} » attendu, « {valeur} » trouvé')
        self.rang += 1
        return genre, valeur

    def expression(self):
        genre, valeur = self.avance()
        if genre == 'texte':
            noeud = ('texte', valeur[1:-1].replace("''", "'"))
        elif genre == 'nombre':
            noeud = ('nombre', float(valeur) if '.' in valeur else int(valeur))
        elif genre == 'nom':
            self.avance('(')
            arguments = []
            while self.suivant()[1] != ')':
                arguments.append(self.expression())
                if self.suivant()[1] == ',':
                    self.avance(',')
            self.avance(')')
            noeud = ('appel', valeur, arguments)
        else:
            raise ValueError(f'expression inattendue : {valeur}')
        while self.suivant()[1] in ('.', '['):
            if self.avance()[1] == '.':
                noeud = ('champ', noeud, self.avance()[1])
            else:
                noeud = ('indice', noeud, self.expression())
                self.avance(']')
        return noeud


class Portee:
    """Paramètres et variables d'un modèle (celui du déploiement, ou celui d'un module)."""

    def __init__(self, modele, fournis):
        self.modele = modele
        self.parametres = {}
        self.variables = {}
        declares = modele.get('parameters', {})
        inconnus = sorted(set(fournis) - set(declares))
        if inconnus:
            raise SystemExit(f'paramètre(s) inconnu(s) du modèle : {", ".join(inconnus)}')
        for nom, declaration in declares.items():
            if nom in fournis:
                self.parametres[nom] = fournis[nom]
            elif 'defaultValue' in declaration:
                self.parametres[nom] = self.valeur(declaration['defaultValue'])
            else:
                raise SystemExit(f'paramètre obligatoire absent : {nom}')
            permis = declaration.get('allowedValues')
            if permis is not None and self.parametres[nom] not in permis:
                raise SystemExit(f'paramètre {nom} : valeur « {self.parametres[nom]} » refusée (valeurs admises : {permis})')

    def variable(self, nom):
        if nom not in self.variables:
            self.variables[nom] = self.valeur(self.modele['variables'][nom])
        return self.variables[nom]

    def valeur(self, v):
        """Évalue toutes les expressions d'une valeur JSON (clés d'objet comprises)."""
        if isinstance(v, dict):
            return {self.valeur(cle): self.valeur(x) for cle, x in v.items()}
        if isinstance(v, list):
            return [self.valeur(x) for x in v]
        if isinstance(v, str):
            if v.startswith('[['):
                return v[1:]
            if v.startswith('[') and v.endswith(']'):
                analyse = Analyse(v[1:-1])
                noeud = analyse.expression()
                if analyse.suivant()[0] is not None:
                    raise ValueError(f'fin d\'expression inattendue : {v}')
                return self.evalue(noeud)
        return v

    def evalue(self, noeud):
        genre = noeud[0]
        if genre in ('texte', 'nombre'):
            return noeud[1]
        if genre == 'champ':
            base = self.evalue(noeud[1])
            return Symbole(f'{base}.{noeud[2]}') if isinstance(base, Symbole) else base[noeud[2]]
        if genre == 'indice':
            base, indice = self.evalue(noeud[1]), self.evalue(noeud[2])
            return Symbole(f'{base}[{texte_de(indice)}]') if isinstance(base, Symbole) else base[indice]
        nom, arguments = noeud[1], noeud[2]
        if nom == 'if':
            condition = self.evalue(arguments[0])
            if not isinstance(condition, bool):
                raise ValueError(f'if : condition non évaluable ({condition})')
            return self.evalue(arguments[1] if condition else arguments[2])
        valeurs = [self.evalue(a) for a in arguments]
        if nom == 'parameters':
            return self.parametres[valeurs[0]]
        if nom == 'variables':
            return self.variable(valeurs[0])
        if nom in ('empty', 'equals', 'toLower') and any(isinstance(x, Symbole) for x in valeurs):
            if nom == 'toLower':
                return Symbole(f'toLower({valeurs[0]})')
            raise ValueError(f'{nom} : valeur connue d\'Azure seulement ({valeurs})')
        if nom == 'empty':
            return valeurs[0] is None or valeurs[0] == '' or valeurs[0] == [] or valeurs[0] == {}
        if nom == 'equals':
            return valeurs[0] == valeurs[1]
        if nom == 'toLower':
            return valeurs[0].lower()
        if nom == 'createArray':
            return valeurs
        if nom == 'createObject':
            return {valeurs[i]: valeurs[i + 1] for i in range(0, len(valeurs), 2)}
        if nom == 'concat':
            if all(isinstance(x, list) for x in valeurs):
                return [element for x in valeurs for element in x]
            return ''.join(str(x) for x in valeurs)
        if nom == 'union':
            resultat = {}
            for x in valeurs:
                resultat.update(x)
            return resultat
        if nom == 'json':
            return json.loads(valeurs[0])
        if nom == 'format':
            return re.sub(r'\{(\d+)\}', lambda m: str(valeurs[1 + int(m.group(1))]), valeurs[0])
        if nom in ('reference', 'listKeys', 'subscription', 'tenant', 'uniqueString', 'guid', 'resourceId',
                   'subscriptionResourceId', 'extensionResourceId'):
            return Symbole(f'{nom}({", ".join(texte_de(x) for x in valeurs)})')
        raise SystemExit(f'fonction ARM non prise en charge par evalue-arm.py : {nom}')


def ressources(modele, portee):
    """Ressources évaluées ; un déploiement imbriqué devient ses propres ressources et sorties."""
    resultat = []
    for ressource in modele.get('resources', []):
        if 'copy' in ressource:
            raise SystemExit('boucle « copy » non prise en charge par evalue-arm.py')
        if 'condition' in ressource and portee.valeur(ressource['condition']) is not True:
            continue
        if ressource['type'] == 'Microsoft.Resources/deployments':
            proprietes = ressource['properties']
            if proprietes.get('expressionEvaluationOptions', {}).get('scope') != 'inner':
                raise SystemExit('déploiement imbriqué sans portée « inner » : non pris en charge')
            # Un paramètre est { "value": … } ou une expression qui donne cet objet
            fournis = {nom: portee.valeur(p)['value'] for nom, p in proprietes.get('parameters', {}).items()}
            interne = Portee(proprietes['template'], fournis)
            evaluee = {cle: portee.valeur(v) for cle, v in ressource.items() if cle not in ('properties', 'condition')}
            evaluee['ressources'] = ressources(proprietes['template'], interne)
            evaluee['sorties'] = {nom: interne.valeur(s['value']) for nom, s in proprietes['template'].get('outputs', {}).items()}
        else:
            evaluee = {cle: portee.valeur(v) for cle, v in ressource.items() if cle != 'condition'}
            if 'resources' in ressource:
                raise SystemExit('ressources enfants imbriquées : non prises en charge')
        resultat.append(evaluee)
    return resultat


def conteneurs(liste):
    """(ressource Container App, conteneur) de chaque application, modules compris."""
    for ressource in liste:
        if ressource.get('type') == 'Microsoft.App/containerApps':
            for conteneur in ressource['properties']['template']['containers']:
                yield ressource, conteneur
        yield from conteneurs(ressource.get('ressources', []))


def declarees(liste, retrait=''):
    """« type nom » de chaque ressource déclarée ; celles d'un module suivent son déploiement, en retrait."""
    for ressource in liste:
        yield f"{retrait}{ressource['type']} {ressource['name']}"
        yield from declarees(ressource.get('ressources', []), retrait + '  ')


def demande_dev(liste, trouve=None):
    """Base de dev (sans ses dépendances, propres à chaque modèle) et module de l'application de dev."""
    trouve = {} if trouve is None else trouve
    for ressource in liste:
        if (ressource.get('type') == 'Microsoft.DBforPostgreSQL/flexibleServers/databases'
                and str(ressource.get('name', '')).endswith('/gestion_association_dev')):
            trouve.setdefault('bases', []).append({cle: v for cle, v in ressource.items() if cle != 'dependsOn'})
        internes = ressource.get('ressources', [])
        if any(r.get('tags', {}).get('azd-service-name') == 'web-dev' for r in internes if isinstance(r.get('tags'), dict)):
            trouve.setdefault('applications', []).append({'ressources': internes, 'sorties': ressource['sorties']})
        demande_dev(internes, trouve)
    return trouve


def main():
    arguments = sys.argv[1:]
    commande = arguments.pop(0)
    quelle = arguments.pop(0) if commande == 'env' else None
    with open(arguments.pop(0), encoding='utf-8') as fichier:
        modele = json.load(fichier)
    if commande == 'parametres':
        for nom, declaration in sorted(modele.get('parameters', {}).items()):
            print(nom, declaration.get('type'), json.dumps(declaration.get('defaultValue'), ensure_ascii=False),
                  json.dumps(declaration.get('allowedValues'), ensure_ascii=False),
                  f"longueur-minimale={declaration.get('minLength', 0)}")
        return
    fournis = {}
    for affectation in arguments:
        nom, _, valeur = affectation.partition('=')
        declaration = modele.get('parameters', {}).get(nom, {})
        fournis[nom] = json.loads(valeur) if declaration.get('type', 'string').lower() in ('array', 'object', 'int', 'bool') else valeur
    portee = Portee(modele, fournis)
    evaluees = ressources(modele, portee)
    if commande == 'ressources':
        sorties = {nom: portee.valeur(s['value']) for nom, s in modele.get('outputs', {}).items()}
        json.dump({'ressources': evaluees, 'sorties': sorties}, sys.stdout, ensure_ascii=False, indent=1, sort_keys=True)
        print()
    elif commande == 'declare':
        print('\n'.join(declarees(evaluees)))
    elif commande == 'dev':
        json.dump(demande_dev(evaluees), sys.stdout, ensure_ascii=False, indent=1, sort_keys=True)
        print()
    elif commande == 'env':
        service = {'prod': 'web', 'dev': 'web-dev'}[quelle]
        for ressource, conteneur in conteneurs(evaluees):
            if ressource.get('tags', {}).get('azd-service-name') == service:
                for variable in conteneur['env']:
                    print(f"{variable['name']}=" + (f"@{variable['secretRef']}" if 'secretRef' in variable else str(variable['value'])))
    else:
        raise SystemExit(f'commande inconnue : {commande}')


if __name__ == '__main__':
    main()
