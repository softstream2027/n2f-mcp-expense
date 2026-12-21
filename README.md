# Socle Axelor + Agent IA (Spring AI + MCP)

- `n2f-agent-ai` (8082) : échange session Axelor → JWT, chat (ChatClient + client MCP)
- `mcp-server` (8081) : serveur MCP, tool `countMyExpenses`
- `nginx.conf` : reverse proxy, agent exposé sous `/axelor-erp/agent/`

## Lancer
```bash
cp .env.example .env      # renseigner les valeurs
docker compose up --build
```
Ouvrir Axelor sur `http://localhost/axelor-erp` et se connecter.

## Tester (console du navigateur, onglet Axelor connecté)
```js
const csrf = document.cookie.split('; ').find(c => c.startsWith('CSRF-TOKEN='))?.split('=')[1];
const { access_token } = await (await fetch('/axelor-erp/agent/auth/exchange', {
  method: 'POST', credentials: 'include', headers: { 'X-CSRF-Token': csrf } })).json();

const r = await fetch('/axelor-erp/agent/api/chat', {
  method: 'POST',
  headers: { 'Authorization': 'Bearer ' + access_token, 'Content-Type': 'application/json' },
  body: JSON.stringify({ message: 'Quel est le nombre de mes notes de frais ?' }) });
console.log((await r.json()).answer);
```

## Points à valider avec votre instance Axelor
1. `GET /ws/app/info` renvoie bien `user.id` et `user.login` (`AxelorSessionService.validate`).
2. Entité `com.axelor.apps.hr.db.Expense` et domaine `self.employee.user.id = :uid` (`ExpenseTools`).
3. Si le cookie `CSRF-TOKEN` est absent (ou HttpOnly), adapter `AuthController`.
4. Si Axelor tourne à la racine (`/`), remplacer `/axelor-erp/agent/` par `/agent/` dans nginx et le JS.

## Avant la production
Redis pour les sessions (TTL = durée du JWT), réseau interne ou mTLS pour le MCP, ne jamais journaliser JSESSIONID/CSRF, tests (401 session invalide, JWT expiré, tool OK).

## Mémoire de conversation
`MessageChatMemoryAdvisor` + `MessageWindowChatMemory` (20 derniers messages, en mémoire).
La clé de mémoire est `<userId Axelor>:<conversationId>` : un utilisateur ne peut pas lire la conversation d'un autre.
`DELETE /api/chat/{conversationId}` efface une conversation. Pour la persister : `JdbcChatMemoryRepository` (PostgreSQL).

## Widget de chat
Servi par l'agent : `/axelor-erp/agent/chat-widget.js` (bulle flottante) et `/axelor-erp/agent/widget.html` (plein cadre).

Test rapide (console de l'onglet Axelor connecté, agent lancé avec `-Dspring-boot.run.profiles=local`) :
```js
document.head.appendChild(Object.assign(document.createElement('script'),
  { src: 'http://localhost:8082/axelor-erp/agent/chat-widget.js' }));
```
Intégration permanente : un menu Axelor avec une vue HTML (iframe), dans votre module :
```xml
<action-view name="action-ai-assistant" title="Assistant IA">
  <view type="html" name="http://localhost:8082/axelor-erp/agent/widget.html"/>
</action-view>
<menuitem name="menu-ai-assistant" title="Assistant IA" action="action-ai-assistant"/>
```
En production (nginx) : `name="/axelor-erp/agent/widget.html"` et `AGENT_FRAME_ANCESTORS='self'`.

## Tools MCP (lecture seule, exécutés avec la session de l'utilisateur)
| Tool | Rôle |
|---|---|
| `countMyExpenses` | nombre total de notes de frais |
| `countMyExpensesByStatus` | nombre pour un statut (DRAFT, WAITING_VALIDATION, VALIDATED, REFUSED, CANCELED) |
| `totalMyExpenses` | montant total TTC, filtre statut optionnel (max 500 notes, `truncated` si partiel) |
| `listMyRecentExpenses` | 1 à 20 dernières notes (id, statut, montant TTC, date) + nombre total |
| `getMyExpenseDetails` | notes avec leurs lignes (date, catégorie, TTC, TVA, commentaire) ; une note précise via `expenseId` |

Questions de test : « Combien de notes sont en attente de validation ? », « Quel est le montant total de mes notes validées ? »,
« Liste mes 3 dernières notes. »

Vérifier sur votre instance : `statusSelect` (1 brouillon, 2 en attente, 3 validée, 4 refusée, 5 annulée) et les champs
`inTaxTotal`, `createdOn` de `com.axelor.apps.hr.db.Expense`.

## Tests
```bash
cd mcp-server && mvn test
cd n2f-agent-ai && mvn test
```
Couverts : validation de session (valide, anonyme, 404, HTML, expirée), échange CSRF/JWT (le JSESSIONID n'est jamais dans le jeton),
filtre de clé interne du MCP, requêtes Axelor (cookies, filtre utilisateur, filtre statut, erreurs sans fuite), limitation de débit.

## Durcissement
Limite de 20 requêtes/min/utilisateur (`AGENT_RATE_LIMIT`), erreurs LLM/MCP renvoyées en 502 sans détail.
Reste à faire avec l'infra : sessions dans Redis, mémoire persistée en PostgreSQL.

## Scan de justificatifs
Dans le widget, 📎 → photo du ticket → le modèle vision extrait fournisseur, date, TTC, TVA, devise, catégorie →
l'utilisateur relit/corrige → « Créer le brouillon ».

```
widget ──photo──▶ agent /api/receipts/scan ──▶ modèle vision (sans outils)      [rien écrit]
widget ◀─formulaire pré-rempli──┘
widget ──confirmation──▶ agent /api/receipts/{id}/confirm ──▶ mcp-server /internal/expenses/draft ──▶ Axelor
```
Sécurité : l'écriture n'est PAS un tool MCP (le LLM ne peut pas écrire) ; contenu de l'image traité comme non fiable ;
type d'image vérifié par signature ; 5 scans en attente max par utilisateur, 15 min ; la photo est réduite côté navigateur
(EXIF/GPS supprimés).

**Confidentialité** : l'image est envoyée au fournisseur du modèle vision (Groq par défaut). Vérifiez son contrat de traitement
des données avant usage réel (tickets = noms, fragments de carte...).

### Écriture dans Axelor (activée par défaut ; mode test disponible)
1. `EXPENSE_WRITE_ENABLED=false` (mode test, utile pour déboguer) : « Créer le brouillon » prépare la requête sans l'envoyer. Les lectures
   (employé, société, catégories) sont réelles : elles valident déjà votre modèle de données.
2. Créez à la main une note de frais avec 1 ligne dans Axelor, ouvrez F12 → Réseau, et comparez les corps des requêtes
   `POST /ws/rest/com.axelor.apps.hr.db.Expense` et `…ExpenseLine` avec `ExpenseDraftService.expense()/line()`. Ajustez les champs, puis
   laissez `EXPENSE_WRITE_ENABLED=true` (valeur par défaut). En cas de refus, le détail d'Axelor est dans le log du `mcp-server` (jamais côté client).

### Modèles vision (principal + secours)
`AGENT_VISION_PROVIDER` (groq | gemini) est essayé en premier ; en cas d'erreur ou de réponse illisible, `AGENT_VISION_FALLBACK`
prend le relais (défaut : gemini, ignoré si `GEMINI_API_KEY` est vide). Le log indique quel fournisseur a lu le justificatif.
Lister les modèles accessibles à vos clés :
```bash
curl -s https://api.groq.com/openai/v1/models -H "Authorization: Bearer $GROQ_API_KEY" | grep -o '"id": *"[^"]*"'
curl -s https://generativelanguage.googleapis.com/v1beta/openai/models -H "Authorization: Bearer $GEMINI_API_KEY" | grep -o '"id": *"[^"]*"'
```
Les variables `EMBEDDING_*` ne servent pas encore : elles seront utilisées par le RAG.

### Ligne imbriquée dans `generalExpenseLineList`
La note est créée en une seule requête, la ligne étant imbriquée dans la liste utilisée par le formulaire Axelor
(`expense.lines-field`, variable `EXPENSE_LINES_FIELD`, défaut `generalExpenseLineList`) : Axelor renseigne lui-même la relation
inverse. Comme Axelor ignore sans erreur un champ inconnu, l'agent vérifie ensuite que la ligne est rattachée
(`size(self.<champ>) > 0`) ; sinon la note vide est supprimée (`removeAll`) ou signalée à l'utilisateur.
Les totaux de la note (calculés par la logique métier d'Axelor à l'enregistrement dans l'interface) peuvent rester à 0 tant que
la note n'a pas été ouverte et enregistrée dans Axelor.

### Société active, devise, période, statut
- **Lecture** : toutes les requêtes (tools) sont limitées aux notes de l'employé ET de la **société active** de l'utilisateur
  (`User.activeCompany`, relue à chaque appel). Une note d'une autre société n'est jamais retournée.
- **Création** : `company` et `currency` (devise de la société) sont renseignés ; `period` = période de la société qui contient la
  date du jour (`Period.year.company`, option `EXPENSE_PERIOD_YEAR_TYPE` pour imposer le type d'année) ; si aucune période n'est
  trouvée, la note est créée quand même et le message le signale.
- **Statut initial** : `EXPENSE_INITIAL_STATUS=2` (en attente de validation) ; `1` pour revenir au brouillon.
- **`typeSelect`** : `EXPENSE_TYPE_SELECT` (vide = non envoyé).
Création par API REST : la logique du bouton « Envoyer » d'Axelor (numéro de séquence, notifications, date d'envoi...) n'est pas
exécutée ; vérifiez dans Axelor que la note créée est cohérente.

## Production : agent sous le même domaine qu'Axelor (Caddy)
Le cookie `JSESSIONID` (HttpOnly) n'est envoyé qu'à **son hôte exact** : un agent sur un autre sous-domaine
(`agent-ai.exemple.org` vs `axelor.exemple.org`) ne le reçoit jamais, et l'échange session → JWT échoue
(« Session Axelor introuvable »). Les suffixes publics comme `duckdns.org` empêchent aussi de partager un cookie entre sous-domaines.
Solution : servir l'agent **sous le domaine d'Axelor**, dans le bloc Caddy d'Axelor, avant le `handle` par défaut :

```caddy
{$AXELOR_DOMAIN} {
	tls { protocols tls1.2 tls1.3 }
	import common
	request_body { max_size 20MB }

	# Agent IA : même origine qu'Axelor (cookie de session, pas de CORS)
	handle_path /agent/* {
		reverse_proxy n2f-agent-ai:3001 {
			transport http { read_timeout 120s }
		}
	}

	handle {
		reverse_proxy app:8080 {
			transport http { read_timeout 1800s write_timeout 1800s }
		}
	}
}
```
Le widget se charge alors depuis `https://<domaine-axelor>/agent/chat-widget.js` (ou `/agent/widget.html` en iframe).
Côté conteneurs : `AXELOR_BASE_URL=http://app:8080` pour l'agent et le MCP (réseau interne, sans `/axelor-erp`).
Pas de CORS à configurer (`AGENT_CORS_ORIGINS` vide). Le sous-domaine `agent-ai...` peut rester pour d'autres usages (Telegram, mobile),
mais pas pour l'échange de session du widget.

### Production : « Invalid CORS request » (403) sur /auth/exchange
Tout POST du navigateur porte un en-tête `Origin`, même vers sa propre origine. Derrière Caddy (TLS terminé au proxy), Spring voit
du `http` et juge la requête cross-origin ; sans origine autorisée il répond 403. Deux réglages sur le conteneur de l'agent :
```yaml
AGENT_CORS_ORIGINS: https://${AXELOR_DOMAIN}           # autorise explicitement l'origine d'Axelor
SERVER_FORWARD_HEADERS_STRATEGY: native                # lit X-Forwarded-Proto/Host envoyés par Caddy
```
