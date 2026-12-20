"""Étape droits de compte-copilot.sh : contrôler toutes les cibles avant la première écriture."""
import json
import os
import re
import subprocess
import sys
from uuid import UUID


def az(*arguments):
    resultat = subprocess.run(["az", *arguments, "--output", "json", "--only-show-errors"],
                              stdout=subprocess.PIPE, text=True)
    if resultat.returncode:
        sys.exit("Échec Azure. Vérifiez les opérations déjà effectuées avant de relancer l'aperçu.")
    return json.loads(resultat.stdout)


def ressource(variable, type_azure, groupe):
    nom = os.environ.get(variable, "")
    if not re.fullmatch(r"[A-Za-z0-9-]+", nom):
        sys.exit(f"{variable} absent ou invalide.")
    cible = f"{groupe}/providers/{type_azure}/{nom}"
    if az("resource", "show", "--ids", cible)["id"].lower() != cible.lower():
        sys.exit(f"Ressource différente de celle attendue : {cible}")
    return cible


def verifier_role(role, definition):
    permissions = role["permissions"]
    if (role["roleName"] != definition["Name"] or role["roleType"] != "CustomRole"
            or [s.lower() for s in role["assignableScopes"]] != [definition["AssignableScopes"][0].lower()]
            or len(permissions) != 1
            or sorted(permissions[0]["actions"]) != sorted(definition["Actions"])
            or any(permissions[0].get(k) for k in ("notActions", "dataActions", "notDataActions", "condition"))):
        sys.exit(f"Rôle différent de celui attendu : {definition['Name']}. Aucun rôle existant ne sera modifié.")
    return str(UUID(role["name"]))


def verifier_attribution(droit, objet, cible, role_id):
    if not isinstance(droit, dict):
        sys.exit(f"Attribution non confirmée sur {cible}. Relancez l'aperçu avant de poursuivre.")
    proprietes = droit.get("properties", droit)
    if (proprietes["principalId"].lower() != objet or proprietes["scope"].lower() != cible.lower()
            or proprietes["roleDefinitionId"].split("/")[-1].lower() != role_id or proprietes.get("condition")):
        sys.exit(f"Attribution inattendue sur {cible}. Vérifiez les droits dans IAM.")


def main(upn, objet, appliquer):
    abonnement = os.environ["AZURE_SUBSCRIPTION_ID"]
    nom_groupe = os.environ.get("AZURE_RESOURCE_GROUP", "")
    if not re.fullmatch(r"[\w.()-]+", nom_groupe):
        sys.exit("AZURE_RESOURCE_GROUP absent ou invalide.")
    groupe = f"/subscriptions/{abonnement}/resourceGroups/{nom_groupe}"
    utilisateur = az("rest", "--method", "get", "--url",
                     f"https://graph.microsoft.com/v1.0/users/{objet}?$select=id,userPrincipalName,accountEnabled,userType")
    if (utilisateur["id"].lower() != objet.lower() or utilisateur["userPrincipalName"].lower() != upn
            or utilisateur["accountEnabled"] is not True or utilisateur["userType"] != "Member"):
        sys.exit(f"Cet identifiant ne correspond pas au compte membre actif {upn}.")

    registre = ressource("AZURE_CONTAINER_REGISTRY_NAME", "Microsoft.ContainerRegistry/registries", groupe)
    dev = ressource("AZURE_CONTAINER_APP_DEV_NAME", "Microsoft.App/containerApps", groupe)
    prod = ressource("AZURE_CONTAINER_APP_NAME", "Microsoft.App/containerApps", groupe)
    if dev.lower() == prod.lower():
        sys.exit("Les applications de dev et de production doivent être distinctes.")

    print(f"Compte : {upn} ({objet}) ; groupe : {groupe}")
    roles = [
        ("Construction", [registre], [
            "Microsoft.ContainerRegistry/registries/read",
            "Microsoft.ContainerRegistry/registries/listBuildSourceUploadUrl/action",
            "Microsoft.ContainerRegistry/registries/scheduleRun/action",
            "Microsoft.ContainerRegistry/registries/runs/read",
        ]),
        ("Mise à jour", [dev, prod], [
            "Microsoft.App/containerApps/read",
            "Microsoft.App/containerApps/revisions/read",
            "Microsoft.App/containerApps/write",
        ]),
    ]
    changements = []
    for libelle, cibles, actions in roles:
        nom = f"Gestion Association - {libelle} - {nom_groupe} - {abonnement[:8]}"
        definition = dict(Name=nom, Description=f"{libelle} de l'image de Gestion Association",
                          Actions=actions, AssignableScopes=[groupe])
        existants = az("role", "definition", "list", "--name", nom, "--scope", groupe)
        if not isinstance(existants, list) or len(existants) > 1:
            sys.exit(f"Lecture ambiguë du rôle {nom}.")
        role_id = verifier_role(existants[0], definition) if existants else None
        print(f"{nom} : {'conforme' if role_id else 'à créer'}")
        print("  " + "\n  ".join(actions))
        manquantes = []
        for cible in cibles:
            attributions = az("role", "assignment", "list", "--scope", cible, "--assignee-object-id", objet,
                              "--include-inherited", "--include-groups", "--fill-principal-name", "false",
                              "--fill-role-definition-name", "false")
            if not isinstance(attributions, list):
                sys.exit(f"Attributions illisibles sur {cible}.")
            for droit in attributions:
                verifier_attribution(droit, objet, cible, role_id)
            print(f"  {'Déjà attribué' if attributions else 'À attribuer'} : {cible}")
            if not attributions:
                manquantes.append(cible)
        if manquantes:
            changements.append((definition, role_id, manquantes))

    if not changements:
        print("Les trois attributions sont déjà en place.")
        return
    if not appliquer:
        return
    print("Ces droits permettent de modifier la production. Vérifiez le titulaire et les accès hérités.")
    if input("Tapez MFA pour confirmer que la MFA est imposée et testée, et autoriser les écritures : ") != "MFA":
        sys.exit("Attributions annulées.")
    for definition, role_id, cibles in changements:
        if not role_id:
            role = az("role", "definition", "create", "--role-definition", json.dumps(definition),
                      "--subscription", abonnement)
            role_id = verifier_role(role, definition)
            print(f"Rôle créé : {definition['Name']}")
        for cible in cibles:
            droit = az("role", "assignment", "create", "--assignee-object-id", objet, "--assignee-principal-type", "User",
                       "--role", role_id, "--scope", cible, "--subscription", abonnement)
            verifier_attribution(droit, objet, cible, role_id)
            print(f"Rôle attribué : {cible}")


if __name__ == "__main__":
    try:
        main(sys.argv[1], sys.argv[2], sys.argv[3] == "1")
    except (KeyError, ValueError, TypeError, AttributeError, IndexError) as erreur:
        sys.exit(f"Paramètres ou réponse Azure invalides ({erreur}). Vérifiez les droits avant de relancer.")
    except (EOFError, KeyboardInterrupt):
        sys.exit("Interruption. Relancez l'aperçu pour vérifier les opérations déjà effectuées.")
