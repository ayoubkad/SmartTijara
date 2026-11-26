# Rapport technique SmartTijara — staging

Date : 8 octobre 2026. **IMPLEMENTED BUT NOT DEPLOYED** : le socle staging et les procédures sont préparés. Aucun staging public n’a été provisionné ou déployé. La définition de terminé demandée n’est donc pas atteinte. Aucun réglage Meta, DNS ou production n’a été modifié ; aucun commit/push n’a été créé.

Les labels qualifient chaque preuve : `VERIFIED` désigne une observation réelle ou un contrôle local réussi, dans les limites précisées ; `TESTED WITH MOCKS` désigne des données/événements ou dépendances simulés, même avec PostgreSQL/Redis/Java réels ; `IMPLEMENTED BUT NOT DEPLOYED` désigne du code/configuration présent ; `INFERRED` une hypothèse ou estimation ; `BLOCKED` un prérequis manquant ou un échec empêchant la suite ; `NOT TESTED` un test non effectué. Un test local n’est pas une intégration live.

## A. Audit de l’architecture actuelle

**VERIFIED** — dépôt privé `ayoubkad/SmartTijara`, branche `feature/intagrame`, checkout comportant déjà de nombreux changements utilisateur. Ils ont été conservés ; les diffs Git globaux comprennent des travaux antérieurs, et ne représentent pas uniquement cette tâche. Aucun AGENTS.md trouvé. Terminal, Docker, Compose, GitHub MCP et Meta MCP ont exécuté des opérations réelles. GitHub a confirmé l’accès au dépôt après authentification. Meta a confirmé le rôle administrateur sur l’app SmartTijara. L’inventaire navigateur a fonctionné ; le test d’ouverture local a été refusé.

La base locale comprend Java 21/Spring Boot, PostgreSQL pgvector 15, Redis 7.2.5, FastAPI/Python 3.11 API et worker séparés, Next.js, Evolution 2.3.7, Firecrawl, Langfuse et Prometheus/Grafana/exporters. Plusieurs interfaces d’outils locaux publient leurs ports sur toutes les interfaces. Le `docker-compose.prod.yml` est une ancienne surcharge vLLM/GPU avec référence à chromadb : aucun déploiement production n’est établi par ce fichier.

Le tunnel actif est un Quick Tunnel : HTTPS `mold-rom-foam-legislature.trycloudflare.com` → `cloudflared` → HTTP `127.0.0.1:8765` → Caddy (`Caddyfile.dev`). Next reçoit le trafic applicatif sur 3000 ; Java sur 8080 reçoit API/OAuth et les webhooks Instagram ; les trois lectures `/ai-api` vont vers FastAPI 8001. PostgreSQL/Redis utilisent 5432/6379 en interne. Les réponses `/health` par Caddy et Quick Tunnel ont été HTTP 200, avec vérification TLS du tunnel. Les readiness locales Java et FastAPI ont été HTTP 200. Ces sondes ne prouvent pas la livraison SSE ou l’acceptation d’un provider.

Le chemin AI existant est conservé : webhook → inbox/persistance → Redis Streams → worker partagé → génération → endpoint interne protégé → Meta ou Evolution. Le flux conversations utilise Redis stream borné + Pub/Sub par vendeur → Spring SSE → proxy → EventSource partagé → React Query. Les diagrammes actuel et cible se trouvent dans [README.md](README.md).

**BLOCKED** — aucun connecteur Cloudflare/DNS/VPS configuré ni accès serveur/domaine établi. Caddy et cloudflared sont installés localement, mais aucune configuration de tunnel nommé n’a été trouvée. Il n’existe pas de restauration MCP authentifiée réalisable sans ces accès.

## B. Diagnostic Cloudflare / SSE

**VERIFIED** — le trafic public actuel passe par Quick Tunnel. [Cloudflare indique que Quick Tunnels ne prend pas en charge SSE](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/). C’est une incompatibilité documentée du chemin actuel, mais elle ne prouve pas que chaque incident observé venait uniquement de Cloudflare. Aucun délai navigateur/public n’a été mesuré ici.

Le backend existant fournit `text/event-stream`, des heartbeats de 25 secondes, un timeout emitter de 30 minutes, un nettoyage sur fermeture et un replay Redis limité à 1 000 entrées. Le client partage ses abonnements et possède déjà déduplication/reconnexion/réconciliation. La modification ciblée de cette tâche ajoute aussi une resynchronisation autoritaire de l’overview à chaque ouverture/reconnexion ; cela couvre les gaps qui dépassent le replay conservé.

[Caddy flush automatiquement les réponses text/event-stream](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy). La configuration staging conserve ce comportement, retire `Accept-Encoding` vers les streams et impose `no-store, no-transform`. Elle n’utilise pas `flush_interval -1`, car cette valeur désactive également l’annulation upstream après déconnexion. La compression reste appliquée au frontend.

**VERIFIED / TESTED WITH MOCKS** — l’erreur historique `phone=None` est applicative. Le checkout possédait déjà `UrgentConversationOut.phone` optionnel ; les cas de régression ont réussi. Aucun identifiant Instagram n’a été substitué à un numéro de téléphone.

## C. Architecture staging choisie

**VERIFIED** — le cœur local consomme ~2,6 Gio au relevé ponctuel. **INFERRED** — 4 vCPU/8 Go peuvent convenir à des tests limités ; 16–24 Go et 160–200 Go NVMe apportent davantage de marge. La recommandation actuelle est OVHcloud VPS-4, sous réserve du devis final/disponibilité, comparée à Hetzner et Scaleway dans `VPS_SELECTION.md` ; ce n’est pas un dimensionnement validé par charge. Compose et les Dockerfiles existants suffisent, sans Kubernetes ni nouveau pipeline AI.

**IMPLEMENTED BUT NOT DEPLOYED** — un seul hostname HTTPS détenu et confirmé, DNS actuel direct vers Caddy avec ACME (Cloudflare DNS-only seulement si retenu ultérieurement), allowlist des IP opérateur/VPN, et exception exacte du webhook Instagram GET/POST. Cela réutilise le proxy existant et évite de dépendre de credentials de tunnel supplémentaires. Un tunnel nommé reste une alternative documentée ; aucun ingress redondant n’a été installé. Le proxy Cloudflare orange nécessite une revue séparée des IP de confiance, du firewall et du cache avant activation.

Compose staging est indépendant : surcharger la base locale aurait hérité de noms globaux, ports, env local et services optionnels lourds. Les neuf services cœur sont PostgreSQL, Redis, gateway, index vectoriel, FastAPI API/worker, Next, Evolution et Caddy. Prometheus/Grafana/exporters existants sont optionnels. `staging.smarttijara.com` reste un exemple ; aucune propriété DNS n’a été confirmée.

## D. Modifications effectuées

Les principaux fichiers de cette tâche et leurs responsabilités :

| Fichiers | Objet |
|---|---|
| `docker-compose.staging.yml`, `.env.staging.example` | Stack isolé, env explicite, quotas/restart/readiness, secrets vides |
| `infrastructure/staging/Caddyfile`, `prometheus.yml` | HTTPS/routage/allowlist/SSE et réutilisation du monitoring |
| `api-gateway/Dockerfile`, `.dockerignore`, `ai-service/Dockerfile`, `.dockerignore` | Build Java sans cache local obligatoire, curl readiness, exclusion env/caches, modèle E5 épinglé et offline runtime |
| `ai-service/app/dashboard_auth.py`, `test_dashboard_auth.py`, `requirements.txt` | JWT HS256/issuer/expiration/seller contre merchant_id pour trois GET ; cookie HttpOnly pour EventSource ; forwarding ASGI progressif ; PyJWT 2.15.1 |
| `ai-service/app/worker_readiness.py`, `test_worker_readiness.py`, parties ciblées de `main.py` | Readiness des tâches worker effectivement vivantes, guardian inclus |
| `ai-service/app/private_logging.py`, annotations ciblées de `chat_worker.py` | Filtre staging vers métadonnées explicitement revues, sans traceback |
| `ai-service/app/db.py` | Chargement de la même révision E5 que le cache image ; autres changements du fichier étaient antérieurs |
| `web-widget/hooks/useDashboardOverview.ts`, `tests/dashboard-realtime.test.cjs` | Réconciliation overview à l’ouverture/reconnexion, en conservant le regroupement des invalidations |
| `ConversationSseBroker.java`, son test | Ne plus journaliser un payload Redis malformé ; exception de type seulement |
| `InstagramWebhookMetricsFilter.java`, son test, ajouts ciblés dans `InstagramWebhookInbox.java` | Compteurs/durée/outcomes bornés sans identifiants clients ; persistance après commit |
| `scripts/staging/{validate.py,common.sh,staging.sh,backup.sh,restore-test.sh,public-smoke.py}` | Validation privée, build/deploy/status/smoke, rollback applicatif, sauvegarde et restauration jetable, sonde HTTPS/SSE |
| `scripts/staging/tests/*` | Régressions des protections, provenance des builds et état du déploiement/rollback avec fake Docker |
| `.github/workflows/ci.yml`, `staging.yml` | CI existante renforcée et release manuelle GHCR/SSH sur commit contrôlé |
| `infrastructure/staging/{README.md,OPERATIONS.md,INSTAGRAM.md,REPORT.md,SSE_RESULTS.json}` | Architecture, checklist sécurité, installation/exploitation, procédure providers et preuves |
| `infrastructure/staging/{VPS_SELECTION.md,SSH_SETUP.md,RESOURCE_SNAPSHOT.json,DNS_AUDIT.json}` | Besoins mesurés/estimés, prix officiels comparés, DNS public et procédure SSH future |
| `.gitignore` | Template staging autorisé ; état et preuves privées exclus |

La fixture navigateur existante `web-widget/tests/realtime-channel-fixture.cjs` a aussi été étendue avec événements synthétiques et outage sans replay. Son ouverture a été refusée : aucun résultat navigateur n’en est déduit. Aucun redesign de Conversations Premium V2 ni fonctionnalité produit future n’a été entrepris dans cette tâche.

## E. Sécurité et séparation des environnements

**VERIFIED, configuration locale / IMPLEMENTED BUT NOT DEPLOYED sur serveur** — projet `smarttijara-staging`, volumes/réseaux propres, réseau données interne, aucun port PostgreSQL/Redis/AI/gateway/Evolution publié. Caddy seul expose 80/443 ; monitoring en loopback. Pas de volume externe, container name global, host networking ou conteneur privilégié.

Le validateur refuse env non staging, DB sans suffixe `_staging`, domaine temporaire ou non staging, CIDR trop large, secrets réutilisés ou courts, images non SHA/digest et fuite de ports/volumes. L’environnement du shell ne peut pas surcharger silencieusement les paramètres Compose. Le fichier secrets doit avoir mode 600 ; état/sauvegardes utilisent umask 077 et dossiers 700. Le template ne contient aucun secret réel. La clé de chiffrement Instagram doit être indépendante, Base64/32 octets ; elle ne peut pas être remplacée sur une base contenant des tokens sans re-chiffrement planifié.

FastAPI staging vérifie le JWT Java et l’identité du vendeur sur les trois lectures publiques, sans token dans l’URL. Les routes internes et métriques sont refusées par Caddy ; le webhook Instagram exact reste public, avec HMAC/ownership/idempotence existants. L’issuer staging et les cookies Secure/HttpOnly sont séparés. Une IP autorisée ne remplace pas l’authentification applicative.

Les diagnostics legacy pouvant contenir des informations privées, le stack staging limite Python aux traces revues et Java aux métadonnées de requête, sans Uvicorn/Baileys access logs. Cette politique réduit les logs de diagnostic ; son efficacité sur une stack complète et tous les providers reste à vérifier. Les métriques ajoutées n’ont que des labels bornés. Le monitoring réutilise les règles/dashboards présents ; alertes externes, CPU hôte Prometheus, taux de reconnexion client et outbound Meta normal ne sont pas intégralement instrumentés/validés.

## F. Déploiement et CI/CD

**IMPLEMENTED BUT NOT DEPLOYED** — CI : Maven verify, pytest/flake8 Python 3.11, frontend lint/typecheck/build/tests Node, configuration staging et build/start du cœur sur runner jetable. Les migrations Python arrêtent sur erreur SQL. La suppression de volumes du job Docker se limite au runner CI jetable ; les scripts de release n’en font aucune.

Le workflow release manuel exige un SHA complet ayant une exécution CI réussie du même commit/dépôt, checkout ce SHA, construit trois images GHCR, puis déploie par SSH avec clé hôte épinglée sous l’environnement GitHub `staging`. Les reviewers et règles de branche doivent être configurés par l’administrateur. Aucun job production. La plateforme cible est désormais explicite `linux/amd64` ; les preuves Docker locales ARM64 ne valident pas cette architecture. Aucun workflow GitHub de ce patch non committé n’a été exécuté. Une allowlist SSH stricte nécessite aussi une sortie CI fixe/VPN ; le guide propose un premier déploiement manuel depuis le poste autorisé en attendant.

`staging.sh` valide/pull, démarre les données, sauvegarde avant migration, attend la readiness/Flyway et lance les smoke tests. Les versions current/previous sont protégées ; l’échec ne devient pas une réussite et ne déclenche aucune restauration automatique de schéma. Build local : checkout propre et tags des trois images égaux au SHA exact HEAD ; une référence digest se déploie mais ne sert pas de tag de build. Rollback : images uniquement et revue explicite `--schema-compatible`. Les migrations ne sont pas supposées réversibles.

## G. Résultats des tests

Ces contrôles ont réellement été exécutés. Java/Python/front tournent depuis leur répertoire respectif ; scripts infra depuis la racine. Les compteurs de suites ciblées peuvent se recouvrir : ne pas les additionner comme tests uniques.

| Commande / contrôle | Exit | Résultat et portée |
|---|---:|---|
| `node --test tests/*.test.cjs` | 0 | 137 tests frontend réussis ; aucun navigateur réel |
| `npm run lint`, `npm run typecheck`, `npm run build` | 0 | Pas d’erreur ; warnings existants Next/workspace lockfiles |
| `python -m unittest -v test_dashboard_auth test_worker_readiness` | 0 | 8 tests nouveaux ; JWT/tenant/chunks SSE/tasks/privacy |
| `python -m pytest -q test_chat_worker.py test_instagram_ai.py test_provider_retry_policy.py test_shared_debounce.py test_dashboard.py test_dashboard_auth.py test_worker_readiness.py` | 0 | 184 réussis, 1 skipped ; providers mockés ; DB/Redis local exclus par ports de test inaccessibles |
| `python -m pytest -q test_dashboard.py -k 'urgent_instagram or phone_only_dashboard_cache'` | 0 | 4 réussis, 16 deselected ; régression phone/cache |
| `python -m flake8 . --exclude venv,venv_311,.venv,__pycache__,.pytest_cache --count --select=E9,F63,F7,F82 --show-source --statistics` | 0 | 0 erreur du contrôle syntaxe/noms existant |
| `mvn -B -ntp -Dtest=ConversationSseBrokerTest,InstagramWebhookHmacContractTest,InstagramWebhookInboxDiagnosticsTest,InstagramSecurityIntegrationTest test` | 0 | 58 réussis ; contrats/signature/security/SSE |
| `mvn -B -ntp -Dtest=InstagramConversationPostgresTest,ConversationAiTurnPostgresTest,FlywayV44InstagramSourceMetadataMigrationTest test` | 0 | 51 réussis, 0 skipped ; PostgreSQL Testcontainers réel, providers mockés |
| `mvn -B -ntp -Dtest=InstagramWebhookMetricsFilterTest,InstagramWebhookInboxDiagnosticsTest,ConversationSseBrokerTest test` | 0 | 35 réussis ; dernier contrôle métriques/confidentialité/SSE, chevauchement avec la suite de 58 |
| `python3 scripts/staging/tests/validate_template.py` | 0 | Rendu Compose réel, avec/sans profil monitoring, secrets synthétiques non imprimés |
| `python3 -m unittest discover -s scripts/staging/tests -p 'test_*.py'` | 0 | 7 tests ; configuration réelle, déploiement/rollback/provenance **TESTED WITH MOCKS** |
| `bash -n scripts/staging/*.sh`, py_compile, parsing YAML, `git -c core.fsmonitor=false diff --check` | 0 | Syntaxe/configuration/whitespace, pas une exécution de workflow distant |
| `caddy adapt --config infrastructure/staging/Caddyfile --adapter caddyfile --validate` avec variables synthétiques | 0 | Configuration Caddy validée |
| `docker build -t smarttijara-staging-validation-api:20261008 api-gateway` | 0 | Image Java finale réellement construite |
| `docker build --build-arg NEXT_PUBLIC_API_URL=https://staging.example.com -t smarttijara-staging-validation-web:20261008 web-widget` | 0 | Image Next réellement construite, URL exemple, pas une release distante |
| Ancien `docker build -t smarttijara-staging-validation-ai:20261008 ai-service`, avant correction cache | 1 | Échec historique observé : modèle E5 timeout 600 s, code interne 124 ; remplacé par le build Compose réussi ci-dessous |
| `venv_311/bin/python -m unittest -v test_cache_embedding_model` | 0 | 2 réussis ; export épinglé sans credentials/partiels et refus de poids incomplets |
| Stage de diagnostic modèle interrompu volontairement à 90 s | 1 attendu | RUN 124 ; même cache BuildKit conservé, 1 fichier partiel / 62 914 560 octets observés après interruption |
| `docker compose --progress plain build fastapi fastapi-worker` après correction | 0 | Deux images finales construites, Linux ARM64, délai par défaut 3 600 s ; cache amorcé depuis les seuls poids publics locaux vérifiés |
| `docker run --rm --network none ... --entrypoint python smarttijara-fastapi:latest /tmp/model-proof.py` | 0 | Chargement offline réel à UID 1000, embedding `(1, 768)` fini et normalisé ; cache runtime sans liens, partiels ou token ; mêmes couches fichiers API/worker |
| Imports torch/SentenceTransformer dans image dépendances privée et tests HTTP metadata/premiers octets des poids | 0 | Imports ~2,4 s, HTTP 200 metadata et 206 partiel ; ne valide pas le téléchargement complet/génération |
| `scripts/staging/restore-test.sh <archive-synthétique-protégée>` | 0 | Dump custom réellement restauré dans PostgreSQL sans réseau, extension vector et 2 tables/manifeste ; conteneurs propres supprimés |
| Docker stats/info/images et DNS public via dig/DNS-over-HTTPS | 0 | Relevé de ressources réel ; domaine racine existant, staging NXDOMAIN, aucune propriété/autorisation déduite ; un essai UDP additionnel a échoué par timeout (exit 9) |
| Preuve SSE origine/proxy isolée | 0 | Java/Redis/Caddy réels, données synthétiques ; résultats section I |

Les suites pytest utilisaient explicitement `POSTGRES_HOST=127.0.0.1 POSTGRES_PORT=1 REDIS_URL=redis://127.0.0.1:1 PYTHONPATH=/private/tmp/smarttijara-staging-python-deps:.` et `venv_311/bin/python`, pour éviter le seeding autouse d’une base locale existante.

PyJWT et flake8 ont été installés dans un dossier temporaire dédié pour ces contrôles ; l’environnement Python utilisateur n’a pas été réinstallé. Le premier build IA non borné a été interrompu, puis le build borné a échoué explicitement. Le constructeur modèle supplémentaire a été diagnostiqué séparément ; aucun de ces essais n’est une validation d’image IA. Le correctif suivant a porté le plafond à 3 600 secondes, ajouté un cache BuildKit partagé/verrouillé et un export du seul snapshot public épinglé avec une vérification offline bornée. Le build Compose final et son chargement sans réseau ont ensuite réussi sur ARM64. Après le test d'interruption conservant 60 Mio de poids partiels, les poids complets de l'ancienne image locale ont été réutilisés après comparaison SHA-256 avec les métadonnées LFS officielles. Il ne s'agit pas d'un nouveau téléchargement intégral validé sur cette connexion. Les résultats sans données privées figurent dans [AI_BUILD_RESULTS.json](AI_BUILD_RESULTS.json). Aucun container applicatif existant n'a été redémarré ; les nouvelles images restent à tester avec les dépendances staging. Les dépendances transitives/PyTorch et tags d’infrastructure ne sont pas tous verrouillés par digest ; aucun build bit pour bit n’est promis.

La restauration valide la mécanique pg_dump/pg_restore sur données synthétiques, pas la sauvegarde d’une vraie base staging, sa reprise métier, sa rétention ni sa copie hors site. Ces éléments restent **NOT TESTED / BLOCKED** tant que le serveur et le stockage protégés ne sont pas choisis.

## H. Vérifications Instagram

**VERIFIED** — accès Meta admin à l’application SmartTijara ; `list_subscriptions` retourne une liste vide. Cette surface générique ne démontre pas l’absence d’un callback Instagram Login ailleurs dans le dashboard. Le callback configuré réellement chez Meta n’a pas pu être confirmé ; le callback du code/env utilise le Quick Tunnel. Aucun changement provider effectué.

**TESTED WITH MOCKS** — HMAC, security, ownership, déduplication, echo filtering et AI claims/persistence sur PostgreSQL jetable ont été vérifiés. Le pipeline existant n’a pas été reconstruit. Le succès Instagram historique décrit par l’utilisateur est distingué des tests de cette tâche.

**NOT TESTED** — nouveau GET challenge public staging, POST Meta réel, génération provider réelle, acceptation outbound, réception physique du message et régression WhatsApp live. Les étapes exactes et la proposition de callback/redirect pour une application test séparée figurent dans [INSTAGRAM.md](INSTAGRAM.md). Toute sauvegarde externe de cette proposition nécessite l’autorisation demandée par l’utilisateur ; le callback qui fonctionne doit être préservé.

## I. Vérifications SSE

**TESTED WITH MOCKS** — contrôle isolé pendant 130 secondes d’observation, avec Java final, PostgreSQL/Flyway réel, Redis et Caddy réels. Un vendeur synthétique et quatre événements Redis synthétiques ont été utilisés ; aucun message existant ou vrai compte n’a été lu/copié. Deux flux HTTP loopback observés en parallèle : origine Java et proxy Caddy. La copie de configuration proxy utilisait HTTP sur un port éphémère local : aucun HTTPS public mesuré.

| Mesure | Origine Java | Caddy local |
|---|---|---|
| HTTP / MIME | 200 / text/event-stream | 200 / text/event-stream |
| Cache | no-cache | no-store, no-transform |
| Compression SSE | absente | absente |
| Heartbeats observés | 5 | 5 |
| Événements reçus progressivement | 4/4 | 4/4 |
| Délais publish Redis → lecture HTTP, ms | 9,93 ; 8,60 ; 7,41 ; 3,38 | 9,97 ; 8,15 ; 7,48 ; 3,29 |

Après fermeture, un événement a été ajouté au stream sans Pub/Sub puis la connexion rouverte avec `Last-Event-ID` : cet événement conservé a été reçu. Cette preuve couvre un replay dans la fenêtre existante, pas un replay illimité ni un outage navigateur avec perte des entrées. Les routes privées actuator/internal/AI chat ont retourné 404 via la configuration staging.

Les agrégats sans données privées sont enregistrés dans [SSE_RESULTS.json](SSE_RESULTS.json). Les tests de cache/réconciliation/déduplication frontend ont réussi. **NOT TESTED** : browser EventSource réel/rendu UI, fermeture/réouverture de tab, déconnexion réseau du navigateur, durée de connexion/latence au hostname public, règles Cloudflare. L’ouverture de la fixture locale a été refusée par l’outil navigateur ; aucun navigateur alternatif n’a été utilisé pour contourner ce refus.

## J. Limitations

- **BLOCKED** : VPS dédié, hostname possédé, accès DNS/SSH et secrets staging disponibles de manière sécurisée ; aucune URL staging réelle.
- **NOT TESTED** : nouveau téléchargement intégral réseau et build AMD64/GitHub des images IA corrigées ; le build local ARM64 avec cache public vérifié et son embedding offline sont **VERIFIED**. La readiness des nouvelles images contre la DB/Redis staging reste à exécuter. Les cache mounts ne persistent pas par défaut entre runners GitHub distincts.
- **IMPLEMENTED BUT NOT DEPLOYED** : Compose/ingress/CI/release/monitoring. Aucune exécution GitHub ou release GHCR/SSH de ces changements.
- **NOT TESTED** : auth/login complet sur staging, upload Cloudinary, import Firecrawl, Google OAuth, workers nouveaux en stack staging, TLS/ACME staging, santé Evolution indépendante et métriques/alertes sur serveur.
- **NOT TESTED** : providers Instagram/WhatsApp live et réception destinataire ; pannes réelles API/worker/Redis, reprises et absence de renvoi double sur la stack publique.
- La reprise des pending d’un ancien consumer ingestion n’est pas couverte par le worker existant ; le chat worker a déjà reclaim/DLQ. Ce point métier est documenté pour une reprise contrôlée, sans modification de son traitement dans cette tâche.
- Les métriques supplémentaires et logs safe n’équivalent pas à une observabilité exhaustive. Notifications d’alertes, envoi normal Meta et taux de reconnexion UI restent à compléter/valider.

## K. Guide d’utilisation

Choix VPS/DNS : [VPS_SELECTION.md](VPS_SELECTION.md). Accès SSH sécurisé : [SSH_SETUP.md](SSH_SETUP.md). Installation/prérequis : [README.md](README.md). Exploitation et limites : [OPERATIONS.md](OPERATIONS.md). Exécuter ces commandes depuis une release propre, seulement sur le VPS staging confirmé, après création du fichier secrets mode 600 :

```bash
export STAGING_ENV_FILE=/etc/smarttijara/staging.env
export STAGING_STATE_DIR=/opt/smarttijara-staging/state
scripts/staging/staging.sh validate
scripts/staging/staging.sh build   # checkout Git propre et images taggées HEAD
scripts/staging/staging.sh deploy  # ou trois références d’images connues
scripts/staging/staging.sh status
scripts/staging/staging.sh smoke
scripts/staging/backup.sh
scripts/staging/restore-test.sh /chemin/protege/postgres.dump
scripts/staging/staging.sh rollback --schema-compatible
python3 scripts/staging/public-smoke.py https://HOSTNAME-STAGING-CONFIRME
python3 scripts/staging/public-smoke.py https://HOSTNAME-STAGING-CONFIRME --jwt-file /chemin/protege/jwt-test --seconds 150
```

Consulter les logs uniquement sur le serveur en privé, sans partager leur contenu brut :

```bash
docker compose --project-name smarttijara-staging --env-file "$STAGING_ENV_FILE" -f docker-compose.staging.yml logs --tail=100 api-gateway fastapi fastapi-worker caddy
docker stats --no-stream
```

Le workflow distant distribue des images déjà construites et une archive de configuration ; `build` local exige aussi les sources et un checkout Git propre. Ne pas mélanger les Compose local/prod/staging. Ne pas utiliser `down --volumes`, réinitialiser une base ou inverser Flyway pour une release normale.

## L. Prochaines étapes

1. Choisir/configurer le VPS proposé, confirmer la maîtrise de la zone existante pour ajouter seulement le record `staging`, puis fournir hostname staging et VPS dédié/IP/profil SSH, sans publier de clé privée dans le chat ; confirmer les IP opérateur/VPN et la clé hôte SSH hors bande.
2. Préparer secrets séparés sur le serveur, DNS-only, firewall/ACME et lecture GHCR ; vérifier que l’image IA se construit et charge le modèle hors ligne avec les readiness réelles.
3. Relire/committer les changements souhaités du checkout sans perdre les travaux antérieurs ; configurer GitHub environment/reviewers/secrets/variable d’origine, passer la CI du SHA exact puis lancer la release staging.
4. Choisir app/compte Meta test isolés. Examiner le callback réel dans le dashboard ; présenter la modification précise et obtenir l’autorisation avant toute sauvegarde Meta.
5. Vérifier HTTPS/login, GET challenge puis POST/DM réel, AI outbound et réception physique, SSE navigateur >120 s et reconnexion/réconciliation ; contrôler WhatsApp et les pannes sur comptes/données test.
6. Provisionner sauvegarde quotidienne chiffrée hors site/rétention/restaurations régulières et compléter les métriques/alertes restantes. Aucun lancement production n’est inclus.
