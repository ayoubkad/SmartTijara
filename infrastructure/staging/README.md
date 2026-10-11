# SmartTijara staging — architecture et installation

État au 8 octobre 2026 : **IMPLEMENTED BUT NOT DEPLOYED**. Aucun VPS ni domaine administrable n'a été fourni. Production inchangée. Lire `VPS_SELECTION.md` pour le choix économique du serveur et le relevé DNS, `SSH_SETUP.md` pour l’accès sécurisé, `REPORT.md` pour les résultats mesurés et `OPERATIONS.md` pour les commandes.

## Architecture constatée — VERIFIED

Branche `feature/intagrame`, dépôt GitHub privé `ayoubkad/SmartTijara`, nombreux changements utilisateur déjà présents. Aucun `AGENTS.md` trouvé dans le dépôt ou ses parents. Docker 29.8.2 et Compose 5.5.1 fonctionnels. GitHub MCP a nécessité une authentification acceptée puis a confirmé l'accès administrateur au dépôt. Meta MCP a confirmé un accès administrateur à l'application SmartTijara. L'inventaire navigateur fonctionne, mais l'ouverture du test local a été refusée.

Le client MCP ne configure aucun serveur Cloudflare/DNS/VPS. `cloudflared` et Caddy sont installés. Aucun fichier de tunnel nommé trouvé. L'absence de connecteur ou de credentials ne peut être corrigée en inventant une configuration authentifiée ; les accès DNS/serveur restent **BLOCKED**.

```mermaid
flowchart TD
  Browser[Browser / Meta] -->|HTTPS trycloudflare.com| Quick[Cloudflare Quick Tunnel]
  Quick -->|HTTP 127.0.0.1:8765| Caddy[Caddyfile.dev sur Mac]
  Caddy -->|reste des routes :3000| Next[Next.js]
  Caddy -->|api / oauth / actuator :8080| Java[Spring Boot]
  Caddy -->|3 GET ai-api :8001| AI[FastAPI API]
  Meta[Instagram webhook] --> Quick
  Java --> PG[PostgreSQL pgvector :5432]
  Java --> Redis[Redis :6379]
  Redis --> Worker[FastAPI worker]
  Worker --> AI
  Worker -->|secret interne| Java
  Java --> Providers[Instagram Meta / Evolution WhatsApp]
  Redis -->|stream + Pub/Sub par vendeur| Java
  Java -->|SSE| Caddy
  Caddy --> Quick
  Quick --> Browser
```

L'origine active cloudflared est `http://127.0.0.1:8765`, le fichier actif est `Caddyfile.dev`. La configuration publique actuelle utilise `mold-rom-foam-legislature.trycloudflare.com`. `/health` via Caddy et via ce tunnel répond HTTP 200 ; le certificat du tunnel a passé la vérification TLS. Cela ne prouve aucune livraison SSE. L'API et FastAPI locaux ont chacun répondu 200 à leurs sondes de readiness. PostgreSQL, Redis et les principaux services sont sains selon Docker ; Next et Evolution n'ont pas de healthcheck dans la base locale. Plusieurs outils locaux de supervision et Langfuse publient sur toutes les interfaces.

Les routes `/ai-api` de développement sont limitées à trois GET mais le code initial FastAPI ne vérifiait pas l'identité vendeur. La correction ajoutée est obligatoire dans le stack staging ; le mode local reste inchangé pour préserver le checkout utilisateur. PostgreSQL/Redis sont déjà publiés sur loopback en local. Le fichier `docker-compose.prod.yml` est une surcharge ancienne vLLM/GPU avec référence à `chromadb`, ce n'est pas une preuve de déploiement production.

## Choix cible — INFERRED / IMPLEMENTED BUT NOT DEPLOYED

Un VPS Linux indépendant, Docker Compose et Caddy suffisent. Les containers cœur locaux utilisent ~2,6 Gio à l’instant observé ; ce n’est pas un benchmark de capacité. 4 vCPU/8 Go peuvent convenir à des tests limités ; 16–24 Go apportent une marge plus confortable. La comparaison actuelle recommande OVHcloud VPS-4 (24 Go/200 Go) sous réserve du devis/disponibilité ; voir `VPS_SELECTION.md`. L'API et le worker AI utilisent le même image Python ; le modèle E5 est chargé dans deux processus. Pas de GPU nécessaire pour le chemin Gemini actuel.

| Ingress | Avantages | Conditions |
|---|---|---|
| Tunnel Cloudflare nommé | Nom stable, ports entrants fermés, SSE pris en charge | Compte/zone, tunnel credentials, configuration Access et exceptions webhook |
| Caddy HTTPS direct — retenu | Caddy existant, moins de composants/credentials, comportement SSE documenté | VPS, DNS, ports 80/443, certificats ACME, restrictions opérateurs |

La version initiale cible **le DNS actuel directement vers Caddy** (ou Cloudflare DNS-only si la zone y est déjà gérée), avec allowlist des IP de sortie opérateur/VPN dans Caddy. Ne pas activer le proxy orange avant d'avoir validé la confiance dans les IP Cloudflare, le firewall d'origine, les règles de cache et l'accès. Le fichier n'accorde aucune confiance aux headers `X-Forwarded-For` reçus de clients arbitraires. Cloudflare Access/tunnel nommé reste une alternative future, aucun deuxième ingress n'a été installé.

```mermaid
flowchart TD
  Users[Opérateurs / VPN] --> DNS[DNS staging détenu et confirmé]
  Meta[Meta] --> DNS
  DNS -->|HTTPS 443 ACME| Caddy[Caddy staging]
  Caddy -->|GET/POST webhook exact HMAC| Java[Spring Boot]
  Caddy -->|IP autorisée + JWT/CSRF| Next[Next.js]
  Caddy -->|IP autorisée + JWT| Java
  Caddy -->|3 GET JWT + seller_id| AI[FastAPI API]
  Java --> Data[Network data interne PostgreSQL + Redis]
  AI --> Data
  Worker[FastAPI worker supervisé] --> Data
  Worker --> AI
  Worker -->|secret interne| Java
  Java --> Evolution[Evolution staging isolé]
  Java --> MetaOut[Meta API]
  Monitor[Prometheus / Grafana optionnels loopback] --> Java
  Monitor --> AI
```

Un seul hostname réduit CORS et les problèmes de cookies ; `staging.smarttijara.com` est un **exemple non confirmé**. Le template laisse `STAGING_HOSTNAME` vide. Le DNS public de `smarttijara.com` existe et indique une zone associée à Hostinger ; `staging.smarttijara.com` renvoie NXDOMAIN. La propriété et l’accès à la zone restent à confirmer. Aucun record n’a été changé ; aucun transfert de nameservers n’est requis. `api-staging` n'est pas nécessaire pour ce chemin même origine.

Un Compose indépendant est volontaire : une surcharge minimale de la base héritait des noms globaux, du `.env` local, des ports, de nombreux services Firecrawl/Langfuse et de credentials d'exemple. Les Dockerfiles, migrations, init SQL et script d'index existants sont réutilisés. L'import catalogue peut employer Firecrawl hébergé ; fournir une clé staging pour le tester. Les services Firecrawl/Langfuse locaux ne sont pas copiés dans le stack minimal.

## Installation après fourniture des accès

1. Confirmer un VPS dédié, son IP, un utilisateur SSH et une clé hôte vérifiée. Installer Docker/Compose depuis leur documentation officielle ; Compose 2.24+ avec `--wait` et `config --format json` requis. Ne pas déployer ce projet sur le serveur production.
2. Confirmer la propriété d'un hostname staging. Créer ses A/AAAA vers ce VPS uniquement, DNS-only. N'ajouter AAAA que si IPv6 et firewall sont réellement configurés. Autoriser 80/443 et SSH limité aux opérateurs. Aucun autre port application ou données public.
3. Copier le template vers `/etc/smarttijara/staging.env`, mode 600, lisible par le compte déployeur. Remplir les valeurs indépendantes depuis un gestionnaire de secrets. Ne jamais coller de secret dans un ticket, le chat ou Git. Les mots de passe PostgreSQL/Redis doivent être hexadécimaux pour leurs URI.
4. Choisir une application Meta de développement/test séparée et des comptes autorisés avant d'activer Instagram. Voir `INSTAGRAM.md`. Les URLs OAuth et frontend sont dérivées du hostname. Les cookies sont Secure et HttpOnly ; JWT issuer `smarttijara-staging`. Utiliser un client Google séparé si nécessaire.
5. Configurer GHCR en lecture sur le VPS pour les images privées. Créer l'environnement GitHub `staging` avec reviewers/restriction de branche et les quatre secrets SSH décrits dans `OPERATIONS.md`. L'action ne crée pas elle-même ces protections.
6. Relire/committer les changements voulus sans écraser ceux du développeur, faire passer la CI sur ce SHA puis déclencher le workflow staging. Les images runtime ont un tag SHA complet ; les références digest sont acceptées. Le build local de release refuse un checkout sale.
7. Vérifier HTTPS, application login, webhook GET puis POST, SSE HTTP et navigateur, Instagram/WhatsApp réels et réception sur le compte test avant de considérer staging prêt.

## Sécurité et observabilité

- Volumes et réseaux appartiennent à `smarttijara-staging`, sans noms globaux ni volumes externes. Réseau données `internal: true`, sans ports hôte. Les services ayant besoin d'API externes utilisent aussi le bridge applicatif.
- Caddy publie seulement 80/443. Les outils internes, AI `/chat`/`ingest`/admin, métriques et webhooks Evolution ne sont pas routés publiquement. Evolution envoie ses événements au gateway interne, protégé par le secret existant.
- Caddy autorise publiquement seulement GET/POST du webhook Instagram exact et `/healthz`, sans interactive login. HMAC, ownership, idempotence et protection contre les echoes restent dans le code existant. OAuth callback nécessite une IP opérateur autorisée car c'est une redirection du navigateur.
- FastAPI vérifie HS256, issuer, expiration et UUID `seller_id` contre le `merchant_id` des trois lectures. EventSource réutilise le cookie HttpOnly Java ; aucun token FastAPI n'est placé dans une URL. Middleware ASGI direct, sans agrégation de chunks SSE.
- SSE conserve 25 s de heartbeat et 30 minutes de délai serveur. Caddy flush automatiquement `text/event-stream`, retire la demande de compression en amont, et impose `no-store, no-transform` aux routes concernées. Pas de `flush_interval -1`, qui supprimerait l'annulation amont après déconnexion. Le backend nettoie ses emitters et conserve un replay Redis borné ; aucun replay illimité garanti.
- Les traces Python legacy peuvent contenir des champs client ; en staging, le filtre root n'émet que les traces explicitement revues `safe_ai_trace`, sans traceback. Le gateway staging désactive les logs génériques et conserve les métadonnées de requête. Uvicorn access logs et Baileys logs sont désactivés. Ce choix réduit les diagnostics libres : readiness/metrics et fichiers d'erreur de sauvegarde protégés servent au diagnostic. Réactiver des logs détaillés seulement sur données synthétiques après revue.
- `STAGING_MONITORING=true` active Prometheus/Grafana/exporters existants, avec mot de passe Grafana fort et volumes persistants. Ports UI loopback seulement. Le profil reprend les règles/dashboards existants, sans cAdvisor privilégié ni nouvel agent hôte. CPU/mémoire/santé conteneurs se consultent aussi via Docker ; aucune alerte externe n'a été provisionnée.
- Métriques SSE active/opened/closed avec raisons bornées ; Instagram requests/delivery/duration, skipped par raison fixe, persistence saved/duplicate après commit ; métriques AI de durée/concurrence/échecs et Redis lag/pending existantes. Aucun identifiant client dans les labels ajoutés. Le taux de reconnexion, l'outbound normal Meta et les délais frontend nécessitent encore validation/instrumentation complémentaire : ne pas les considérer mesurés.

Le chiffrement des tokens Instagram nécessite une clé Base64 de 32 octets indépendante. La rotation exige une stratégie de re-chiffrement ; ne pas modifier cette clé sur une base contenant des tokens sans plan. Les sauvegardes doivent conserver la version de clé séparément et en sécurité. Aucun secret local n'a été copié dans ce template.


## Checklist de sécurité avant ouverture

Les vérifications locales concernent la configuration, pas une protection déjà déployée.

- [x] **VERIFIED configuration** : Compose dédié ; aucun volume/réseau externe ou port interne exposé.
- [x] **VERIFIED tests** : refus env production, tunnel temporaire, secrets faibles/réutilisés, images sans SHA/digest et surcharge depuis le shell.
- [x] **VERIFIED tests** : contrôle JWT/issuer/expiration/vendeur sur les lectures FastAPI ; HMAC/ownership/echo/idempotence existants conservés.
- [x] **VERIFIED local** : routes internes/métriques refusées par Caddy et stream HTTP progressif ; aucun token dans l’URL SSE.
- [x] **VERIFIED synthétique** : archive PostgreSQL restaurée dans un conteneur sans réseau ; aucune suppression de données existantes.
- [ ] **BLOCKED** : hostname/VPS dédiés confirmés, DNS/ACME/firewall/allowlist vérifiés sur le serveur.
- [ ] **BLOCKED** : secrets indépendants provisionnés, fichier mode 600, images IA/API/web vérifiées en stack complète.
- [ ] **NOT TESTED** : callback Meta de test autorisé, login/OAuth, DM réel et réception physique, WhatsApp et SSE navigateur public.
- [ ] **NOT TESTED** : alertes serveur, sauvegardes chiffrées hors site et rétention/restauration régulières.
- [ ] **NOT TESTED** : reviewers/règles GitHub effectifs, release distante et rollback compatible sur staging.
