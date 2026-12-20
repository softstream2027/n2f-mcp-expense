# SoftStream Expense MCP

Serveur MCP (Java 21, Spring Boot 3.5, Spring AI 1.1.8, Streamable HTTP) pour les notes de frais Axelor.

## Demarrage
    cp .env.example .env      # completer, puis :
    set -a; . ./.env; set +a
    mvn clean package
    java -jar target/softstream-expense-mcp-0.0.1-SNAPSHOT.jar

Endpoint : http://127.0.0.1:8090/mcp (`Authorization: Bearer <JWT>`). Le JWT doit etre signe avec le secret partage
`MCP_JWT_SECRET` (au moins 32 caracteres) et contenir les claims requis, dont `employeeId` et l'audience `mcp-n2f`.

L'endpoint `POST /auth/token` accepte `{"username":"...","password":"..."}` et doit etre expose uniquement sur HTTPS. MCP verifie les identifiants
sur Axelor, associe le compte par `User.code` a un unique `Employee`, verifie son role N2F, puis retourne un JWT HS256
valide cinq minutes. Le mot de passe n'est ni conserve ni journalise. Le client de l'agent doit utiliser ce jeton pour
chaque connexion MCP utilisateur ; ne pas remettre `MCP_API_KEY` comme Bearer statique.

## Outils
| Domaine | Outils actuellement exposes |
|---|---|
| Notes | `list_my_expenses`, `list_team_expenses`, `get_expense`, `print_expense` |
| Equipe et justificatifs | `list_my_team`, `list_attachments` |

Le code actuellement present est en lecture seule. Les outils de creation/modification de lignes mentionnes dans
les anciennes notes d'integration ne sont pas exposes par ce serveur.

## Regles de securite
- Modification et suppression uniquement sur des notes en brouillon.
- `confirm=false` donne un apercu. Le LLM pouvant mettre `true` lui-meme, l'agent doit obtenir l'accord humain.
- Les outils MCP lisent Axelor avec le compte de service configure sur le serveur ; lui donner des droits limites.
- L'identite utilisateur est verifiee via `POST /auth/token`. La recherche utilise `User.code` comme identifiant de
  connexion et refuse les comptes sans exactement un employe ou sans role N2F. Confirmer ce champ sur votre instance.
- Exposer `/auth/token` uniquement sous HTTPS, conserver `MCP_JWT_SECRET` prive et mettre un reverse proxy avec une
  limitation de debit adaptee a votre deploiement.

## Integration avec l'agent existant
L'agent appelle `POST /auth/token` avec les identifiants saisis par l'utilisateur, puis ouvre une connexion MCP
distincte avec le JWT emis. Le JWT porte l'employe verifie ; aucun `employeeId` fourni par le client ou le modele ne
sert a signer l'identite.

## A valider sur votre instance
1. Champs Axelor (verifies sur la branche master d'axelor-open-suite ; votre version peut differer).
2. Totaux de la note (inTaxTotal) apres rattachement : Axelor les calcule parfois seulement depuis l'ecran.
3. Droits du compte de service sur DMSFile et MetaFile.

## Non couvert
Workflow confirmer / valider / refuser / rembourser (a brancher sur les actions Axelor, pas en
ecrivant statusSelect), lignes kilometriques, modification de l'en-tete de note.

## Docker

Créer le fichier local `.env` à partir de `.env.example`, puis démarrer avec Docker Compose :

```bash
cp .env.example .env
# renseigner les valeurs Axelor et MCP_JWT_SECRET (au moins 32 caracteres, obligatoire)
docker-compose up -d --build
```

Generer une valeur aleatoire pour `MCP_JWT_SECRET` (par exemple `openssl rand -hex 32`), la mettre dans `.env`,
puis redemarrer le conteneur. Le meme secret doit etre utilise par le service qui emet les JWT.

Endpoint : `http://127.0.0.1:8090/mcp`.

Image Docker locale :

```bash
docker build -t softstream2027/n2f-mcp-expense:latest .
docker run --rm -p 8090:8090 --env-file .env softstream2027/n2f-mcp-expense:latest
```

## Publication Docker Hub

Le pipeline GitHub Actions publie `softstream2027/n2f-mcp-expense` lors des pushes vers `main`/`master` et des tags `v*`.

Dans GitHub, ajouter les secrets du dépôt :

- `DOCKERHUB_USERNAME` : `softstream2027`
- `DOCKERHUB_TOKEN` : token d'accès Docker Hub

Images générées : tag `latest`, SHA du commit et tag de version (par exemple `v1.0.0`).

Pour lancer directement l'image publiée :

```bash
docker-compose pull
docker-compose up -d
```

## Publication GitHub

```bash
git init
git add .
git commit -m "Initial commit"
git branch -M main
git remote add origin https://github.com/softstream2027/n2f-mcp-expense.git
git push -u origin main
```
