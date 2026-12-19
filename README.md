# SoftStream Expense MCP

Serveur MCP (Java 21, Spring Boot 3.5, Spring AI 1.1.8, Streamable HTTP) pour les notes de frais Axelor.

## Demarrage
    cp .env.example .env      # completer, puis :
    set -a; . ./.env; set +a
    mvn clean package
    java -jar target/softstream-expense-mcp-0.0.1-SNAPSHOT.jar

Endpoint : http://127.0.0.1:8090/mcp (`Authorization: Bearer <JWT>`). Le JWT doit etre signe avec le secret partage
`MCP_JWT_SECRET` (au moins 32 caracteres) et contenir les claims requis, dont `employeeId` et l'audience `mcp-n2f`.

## Outils
| Domaine | Outils |
|---|---|
| Notes | search_expenses, get_expense, create_expense, add_expense_lines, delete_expense |
| Lignes | search_expense_lines, get_expense_line, create_expense_line, update_expense_line, delete_expense_line |
| Justificatifs | list_attachments, add_expense_line_attachment, delete_attachment |
| Referentiels | search_employees, search_expense_products, search_currencies |

## Regles de securite
- Modification et suppression uniquement sur des notes en brouillon.
- `confirm=false` donne un apercu. Le LLM pouvant mettre `true` lui-meme, l'agent doit obtenir l'accord humain.
- Le serveur agit avec un seul compte Axelor : lui donner des droits limites (module frais).
  L'agent doit imposer l'employeeId de l'utilisateur connecte, sinon il peut lire les frais des autres.

## Integration avec l'agent existant
Les noms `create_expense_line`, `get_expense`, `add_expense_lines` et leurs parametres sont conserves.
Pour les justificatifs, AxelorAttachmentService peut etre remplace par :

    axelorTools.callTool("add_expense_line_attachment", Map.of(
        "expenseLineId", lineId,
        "fileName", file.getOriginalFilename(),
        "contentBase64", Base64.getEncoder().encodeToString(file.getBytes())));

Verifier que `callTool` leve une exception quand le resultat MCP porte `isError`,
sinon un echec serait affiche comme "attached".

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
