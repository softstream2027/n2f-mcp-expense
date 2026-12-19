# pom.xml
```xml
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-security</artifactId></dependency>
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-oauth2-resource-server</artifactId></dependency>
```

# application.yml
```yaml
mcp:
  jwt-secret: ${MCP_JWT_SECRET}          # >= 32 caracteres, obligatoire (pas de defaut)
  jwt-audience: mcp-n2f
  allow-meta-identity: false             # true seulement en dev local, jamais en prod
```
Supprimer `mcp.api-key` / MCP_API_KEY   (plus utilises).

# JWT emis par l'agent (HS256), un par utilisateur final
claims : `iss`, `sub`, `aud=["mcp-n2f"]`, `exp` (<= 5 min), `employeeId` (nombre).
Envoye en `Authorization: Bearer <jwt>`.

# Compte technique Axelor
Lui donner un role en LECTURE SEULE (aucun droit create/write/remove) sur Expense, ExpenseLine, Employee, User,
Role, DMSFile : 2e verrou au cas ou le code serait modifie.

# Fichiers a supprimer du projet
ApiKeyFilter, MyExpenseTools, ExpenseLineTools, AttachmentTools, ReferenceTools, PrintTools (logique deplacee dans AxelorClient.expensePdf + ExpenseTools.printFor), Receipt,
MyExpenseToolsTest (ancien).

# Impression PDF
```yaml
axelor:
  expense-print-action: ${AXELOR_EXPENSE_PRINT_ACTION}   # action Axelor qui imprime la note (rapport BIRT)
```
Si la variable est vide, `print_expense` repond "non configure". Le compte technique doit avoir le droit d'executer
cette action. L'action ne doit pas modifier la note (verifier dans votre module : certaines changent un statut).
