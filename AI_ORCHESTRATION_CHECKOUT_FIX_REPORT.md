# Correctif orchestration IA et reprise de confirmation
Date : 22 octobre 2026 — Afrique/Casablanca.

## A. Causes racines

### Issue A — CONFIRMED, partagé
Les deux moteurs (chat mono-message, utilisé par Instagram et WhatsApp, et chat batch WhatsApp) effectuaient une continuation terminale sans outils après la recherche. Ils ne redispatchaient pas une fonction retournée ensuite. Le parseur pouvait lire plusieurs fonctions, mais le dispatch ordinaire ne traitait que la première.

Le prompt partagé mélangeait résolution du panier et soumission directe, incompatible avec le checkout canonique Instagram. Le fournisseur de secours perdait également des appels multiples et leur protocole natif.

Correction : dispatcher commun `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/main.py:4053`, utilisé aux lignes 4434 et 4720 ; protocole de secours à `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/main.py:2139`.

### Issue B — CONFIRMED, spécifique au checkout Instagram
UNCLEAR conservait le checkout et son résumé mais ne conservait aucune preuve que ce message avait été revu sans approbation. Le tour suivant voyait une source intermédiaire non approuvée et recevait confirmationEligible=false ; Python n'entrait plus dans sa branche de revue.

Correction : sources revues distinctes des sources approuvées dans `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/order/CheckoutContextService.java:257`, enregistrement à la ligne 470, évaluation à la ligne 502.
Une source déjà revue ne peut jamais être reclassifiée en approbation par replay. La nouvelle confirmation doit aussi avoir un occurred_at strictement postérieur à tous les événements UNCLEAR retenus ; les preuves sont relues avec ownership et caractère sémantique à la ligne 535.

WhatsApp ne possède pas cette machine de revue canonique Instagram ; aucun review_checkout ou nouveau tour obligatoire ne lui est ajouté.

## B. Avant / après

Avant :
- Instagram : recherche → Gemini sans outils → texte parfois confirmable sans préparation → confirmation → submit bloqué.
- WhatsApp mono/batch : recherche → Gemini sans outils → impossible de poursuivre normalement vers l'outil métier existant dans ce tour.
- Après UNCLEAR : checkout conservé → source ambiguë intermédiaire → nouvelle revue rendue inéligible.

Après :
```mermaid
flowchart TD
  A["Entrées Instagram / WhatsApp mono / WhatsApp batch"] --> B["Dispatcher partagé borné"]
  B --> C["Recherches vérifiées, résultats cumulés"]
  C --> D["Nouvel appel avec outils éligibles"]
  D --> E["Résolution complète du panier et veto de complétude"]
  E --> F{"Canal"}
  F -- Instagram --> G["prepare_checkout existant"]
  G --> H["Résumé exact Gateway, sans réécriture"]
  H --> I["SENT puis nouveau message client"]
  I --> J["Revue et autorisation Java"]
  J --> K["READY : commande canonique"]
  F -- WhatsApp --> L["Confirmation et submit_order existants"]
  K --> M["OrderService transactionnel inchangé"]
  L --> M
  M --> N["Reçu validé et notification vendeur existante"]
```

```mermaid
flowchart TD
  A["Résumé canonique SENT"] --> B["Message ambigu"]
  B --> C["UNCLEAR : aucune approbation"]
  C --> D["Mémorisation privée des sources revues"]
  D --> E["Nouveau message indépendant et plus récent"]
  E --> F{"Résumé, checkout, connexion et preuves encore valides ?"}
  F -- Non --> G["Refus sûr ou nouveau résumé requis"]
  F -- Oui --> H["Nouvelle revue sémantique"]
  H -- Ambigu ou refus --> I["Aucune commande"]
  H -- Confirmation explicite --> J["Autorisation Java puis READY"]
```

## C. Fichiers modifiés

Deltas ci-dessous par rapport aux sauvegardes au début de cette mission, et non au HEAD déjà sale. Aucun fichier de transport, notification, worker, média ou interface utilisateur n'a été modifié par cette mission.
Les fixtures de certains anciens tests de composant simulent les nouveaux vetos pour garder leur objet (retry, identité, checkout wire) ; les nouveaux tests intégrés utilisent les vrais parseurs/vetos avec réponses fournisseur simulées.

| Fichier | Raison | Ajouts/suppressions de cette mission |
|---|---|---|
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/main.py:1` | Dispatcher commun mono/batch, capacités et budgets, adaptateurs existants, instructions cohérentes, contrôle de complétude et protocole de secours. | 395/334 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/order/CheckoutContextService.java:1` | Mémoriser les sources UNCLEAR revues sans les approuver ; autoriser uniquement une confirmation indépendante et chronologiquement plus récente. | 42/10 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/order/CheckoutContextPostgresTest.java:1` | Reprise après ambiguïté, replays, chronologie, preuves invalides et compatibilité du JSON existant. | 147/1 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_ai_provider_reliability.py:1` | Isoler les décisions sémantiques des contrats de composant existants ; conserver les assertions de transport, données, sécurité et effets métier. | 10/1 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_chat_orchestration_characterization.py:1` | Attentes explicites du nouveau dispatch de recherches multiples ; contrats inchangés maintenus. | 17/7 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_checkout_context.py:1` | Isoler les décisions sémantiques des contrats de composant existants ; conserver les assertions de transport, données, sécurité et effets métier. | 9/0 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_instagram_order_capability.py:1` | Isoler les décisions sémantiques des contrats de composant existants ; conserver les assertions de transport, données, sécurité et effets métier. | 9/0 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_instagram_sequential_orders.py:1` | Isoler les décisions sémantiques des contrats de composant existants ; conserver les assertions de transport, données, sécurité et effets métier. | 8/0 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_instagram_source_policy.py:1` | Isoler les décisions sémantiques des contrats de composant existants ; conserver les assertions de transport, données, sécurité et effets métier. | 4/1 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_order_gateway_characterization.py:1` | Isoler les décisions sémantiques des contrats de composant existants ; conserver les assertions de transport, données, sécurité et effets métier. | 8/0 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_product_grounding_flow.py:1` | Isoler les décisions sémantiques des contrats de composant existants ; conserver les assertions de transport, données, sécurité et effets métier. | 8/0 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_shared_debounce.py:1` | Isoler les décisions sémantiques des contrats de composant existants ; conserver les assertions de transport, données, sécurité et effets métier. | 8/0 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_shared_fallback.py:1` | Isoler les décisions sémantiques des contrats de composant existants ; conserver les assertions de transport, données, sécurité et effets métier. | 13/5 |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/checkout_response_policy.py:1` | Vetos sémantiques bornés et repli informatif rendu uniquement depuis le catalogue vérifié. | 256/0 (new) |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_bounded_tool_continuation.py:1` | Reproducteurs réels des entrées Instagram et WhatsApp mono/batch, appels multiples, limites et panier complet. | 504/0 (new) |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_checkout_response_policy.py:1` | Parseurs stricts, incertitude, budget, contexte multilingue/multimédia et rendu catalogue. | 250/0 (new) |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_backup_tool_contract.py:1` | Schémas imbriqués, historique natif, identifiants et réponses parallèles du fournisseur de secours. | 203/0 (new) |

Ce rapport est le seul fichier documentaire ajouté en plus de ces 17 fichiers de code/tests.

## D. Compatibilité des canaux

| Parcours | Résultat |
|---|---|
| Instagram texte | Prose libre soumise à un veto conservateur ; devis et comparaisons restent possibles. |
| Instagram préparation | Même endpoint et même résumé exact ; jamais de réécriture par Gemini. |
| Instagram après UNCLEAR | Checkout valide réutilisable avec une nouvelle preuve indépendante, sans réentrer toutes les coordonnées. |
| WhatsApp mono | Même identité, confirmation, payload et submit_order ; continuation après recherche désormais possible. |
| WhatsApp batch | Même agrégation chronologique et correction des quantités ; même dispatcher borné. |
| WhatsApp confirmation | Aucun prepare_checkout ou review_checkout Instagram imposé ; aucun nouveau tour client obligatoire. |
| Médias | Octets et MIME des sources conservés dans le contrôle du panier ; URL/identité toujours vérifiées. |
| Notifications vendeur | Transport Evolution, routage, format et réservation transactionnelle inchangés. |

Un repli informatif serveur conserve une photo seulement lorsqu'il présente lui-même un unique produit vérifié correspondant. Il supprime les anciennes métadonnées lorsqu'il remplace le texte par une liste multi-produits.

## E. Autorisation et transactions

- NOT_ELIGIBLE demeure actif, y compris après une recherche.
- UNCLEAR n'est jamais une approbation ; les sources revues sont distinctes des sources approuvées.
- Une confirmation tardivement insérée mais survenue avant/au même instant que l'ambiguïté ne permet pas la reprise.
- SENT exact, checkout/version, source, propriétaire, génération, connexion, expiration et refus/modification restent contrôlés côté Java.
- Une modification ou annulation retire la quote concernée et ses preuves de revue ; elle ne ressuscite pas l'ancienne approbation.
- Le panier est d'abord résolu avec les protections vendeur/ambiguïté existantes, puis un veto sémantique peut bloquer une omission ou quantité incohérente avant HTTP métier.
- Les résultats de préparation et les OrderToolOutcome sont terminaux ; un modèle ne réécrit pas un rejet ou un reçu.
- OrderService, idempotency keys, stock, rollback et réservation des notifications ne sont pas modifiés.
- Les contrôles sémantiques peuvent seulement bloquer : leurs labels ne prouvent jamais qu'un checkout ou une commande existe.

## F. Budgets et performance

| Limite | Comportement |
|---|---|
| Modèle | 3 invocations logiques maximum, contrôles sémantiques compris ; limite non augmentée |
| Recherches | 3 recherches distinctes maximum ; cache local des doublons |
| Dispatch | Au plus 3 recherches et une opération métier terminale ; au plus 20 appels proposés par réponse |
| Préparation | Une seule préparation exécutée par tour ; retour canonique immédiat |
| Appels multiples | Recherches seules traitées complètement ; aliases commande agrégés selon contrat existant ; mélanges lecture/mutation et préparations multiples refusés avant I/O métier |
| Délais | Génération 55 s et Gemini 20 s par défaut inchangés ; deadlines worker/verrous/debounce inchangés |
| Retries | Retries fournisseur sur mêmes contenus, sans rejouer les outils ; opérations métier non réessayées spéculativement |
| Budget épuisé | Refus/clarification ; pour information catalogue, rendu serveur non engageant sans reprendre le texte IA non revu |

Comptages usuels, hors retries fournisseur :
- Instagram recherche → préparation : 3 invocations, dont le contrôle du panier.
- WhatsApp recherche → soumission : 3 ; soumission directe : 2.
- Instagram recherche → réponse informative : 3, contrôle de sortie inclus.
- Instagram confirmation canonique : une revue ; READY ne demande pas une seconde interprétation de la commande.
- WhatsApp recherche → information : 2.
- Un fournisseur de secours peut ajouter une tentative réseau à une invocation logique.

Aucune mesure de coût/tokens ou de latence réelle Gemini n'a été effectuée. Les durées de tests simulés ne constituent pas un benchmark de production.

## G. Tests exécutés

### Python : 854 réussis, 0 échec, 84 ignorés
Python 3.11 dans un conteneur jetable issu de l'image existante smarttijara-fastapi:latest (`sha256:1c48885b20cc2fe265b2e93e27288940233ed07f666c2ca9a5f9b1230507a3a9`).
Réseau Docker désactivé, racine et sources en lecture seule, écriture uniquement tmpfs. conftest automatique non chargé. Le garde temporaire interdit les connexions non simulées ; seules les connexions aux ports Redis enfant créés dans ce conteneur sont permises. Redis 7.4.11 jetable sans persistance, PID vérifié par la fixture.

Les 84 ignorés sont les comparaisons différentielles dont le snapshot Phase 2 externe est absent. Les tests autonomes de caractérisation et les nouveaux reproducteurs ont été exécutés.

Commande finale exécutée depuis `/Users/ayoubkaddioui/IdeaProjects/SmartTijara` :
```sh
docker run --rm --network none --read-only --tmpfs /tmp \
  --env PYTHONDONTWRITEBYTECODE=1 --env PYTEST_DISABLE_PLUGIN_AUTOLOAD=1 \
  --env PYTHONPATH=/tmp/test-deps:/testsupport:/workspace \
  --env PATH=/testbin:/usr/local/bin:/usr/local/sbin:/usr/sbin:/usr/bin:/sbin:/bin \
  --volume /Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service:/workspace:ro \
  --volume /private/tmp/smarttijara-orchestration-test-wheels:/wheels:ro \
  --volume /private/tmp/smarttijara_orchestration_test_guard.py:/testsupport/smarttijara_orchestration_test_guard.py:ro \
  --volume /private/tmp/smarttijara-isolated-redis-runtime:/redis-runtime:ro \
  --volume /private/tmp/smarttijara-test-bin:/testbin:ro \
  --workdir /workspace --entrypoint /bin/sh smarttijara-fastapi:latest -c \
  'python -m pip install --no-index --find-links /wheels --target /tmp/test-deps pytest==8.4.2 pytest-asyncio==1.2.0 >/tmp/install.log &&
   python -m pytest --noconftest -p pytest_asyncio.plugin -p smarttijara_orchestration_test_guard \
   test_bounded_tool_continuation.py test_checkout_response_policy.py test_backup_tool_contract.py \
   test_chat_orchestration_characterization.py test_checkout_context.py test_instagram_order_capability.py \
   test_instagram_sequential_orders.py test_order_gateway_characterization.py \
   test_product_grounding_resolution.py test_product_grounding_flow.py test_ai_provider_reliability.py \
   test_instagram_media_checkout_delivery.py test_instagram_source_policy.py test_catalog_retrieval.py \
   test_catalog_search.py test_shared_debounce.py test_shared_fallback.py \
   -q -rs --disable-warnings --maxfail=10 --tb=short -p no:cacheprovider'
```
Les continuations de ligne ci-dessus restituent la même commande pytest que celle exécutée sur une seule ligne.

Résultat final : 854 passed, 84 skipped en 34,69 s.
Log : `/private/tmp/smarttijara-orchestration-verified-python.log`.
Le reproducteur recherche → préparation était rouge avant correction (continuation retournant une fonction non dispatchée).

### Java : 427 réussis, 0 échec/erreur/ignoré

Depuis `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway` :
```sh
mvn -q clean -Dtest=CheckoutContextPostgresTest test
mvn -q -Dtest=OrderServiceTest,OrderItemPreparationServiceTest,SellerOrderNotificationPostgresTest,ConversationAiTurnServiceTest,ConversationAiTurnPostgresTest test
```

| Suite | Réussis |
|---|---:|
| CheckoutContextPostgresTest | 254 |
| OrderServiceTest | 50 |
| OrderItemPreparationServiceTest | 12 |
| SellerOrderNotificationPostgresTest | 33 |
| ConversationAiTurnServiceTest | 33 |
| ConversationAiTurnPostgresTest | 45 |

PostgreSQL Testcontainers jetable ; transports et Redis Java simulés ; aucune base métier existante utilisée.
Les tests couvrent notamment UNCLEAR puis confirmation fraîche, replays et chronologie, SENT absent/modifié, expiry/reconnexion, achats successifs, téléphone vérifié, concurrence, stock unique, rollback et notification unique.

Logs :
- `/private/tmp/smarttijara-checkout-chronology-tests-verified.log`
- `/private/tmp/smarttijara-orchestration-final-java-adjacent.log`

Quelques premières tentatives ont échoué sur des classes target préexistantes générées par l'IDE ou un démarrage PostgreSQL jetable trop lent ; compilation propre/relance inchangée réussies. Les échecs des premiers scripts de test ont aussi conduit à corriger les fixtures et les attentes des nouveaux contrats, pas à supprimer les garde-fous.

Validation finale : `git diff --check` propre ; analyse syntaxique Python effectuée.
Aucune suite ne prouve à elle seule la sûreté d'un déploiement réel.

## H. Risques et limites

1. Les vetos sémantiques sont probabilistes. Les tests multilingues simulent les verdicts et prouvent les contrats, pas la précision réelle du modèle. Un faux négatif textuel reste possible ; il ne devient jamais une preuve Java autorisant une commande.
2. Le coût additionnel de revue est borné mais doit être mesuré sous charge et avec les quotas réels.
3. Un chemin recherche forcée consommant déjà trois invocations peut fournir des faits catalogue serveur, mais ne peut pas exécuter un contrôle métier supplémentaire : il termine sans transaction.
4. Les drafts déjà bloqués avant l'enregistrement des nouvelles preuves UNCLEAR ne sont pas réhabilités rétroactivement ; un nouveau résumé peut être nécessaire.
5. Les comparaisons Phase 2 sans snapshot externe restent ignorées.
6. Les contextes outils/médias non pris en charge par le fournisseur de secours sont refusés explicitement plutôt qu'aplatis ou inventés.
7. Aucun test avec envoi réel Instagram/WhatsApp ni aucun appel réel Gemini n'a été effectué. Un E2E de staging et une évaluation sémantique réelle restent requis avant déploiement.

## I. Revue Git

HEAD initial et final : ef3633bc98171798a486accf9f05305a59730ce1, détachée.
État initial : 37 fichiers suivis modifiés, 23 fichiers non suivis, +1804/-116 dans le diff suivi.
Les changements antérieurs n'ont pas été réinitialisés ou remplacés.

Cette mission : 13 fichiers suivis touchés et 4 nouveaux fichiers de code/tests, plus ce rapport. Les deltas comparés aux sauvegardes sont listés en C.
État final attendu avec ce rapport : 44 fichiers suivis modifiés et 28 fichiers non suivis. Le diff suivi est +2482/-475 ; les nouveaux fichiers ne figurent pas dans git diff --stat.

Sorties de `git status --short` puis `git diff --stat` (le rapport apparaît en plus comme non suivi) :
```text
M .hippo/hippo.db
 M ai-service/app/chat_worker.py
 M ai-service/app/checkout_context.py
 M ai-service/app/main.py
 M ai-service/test_ai_provider_reliability.py
 M ai-service/test_chat_orchestration_characterization.py
 M ai-service/test_checkout_context.py
 M ai-service/test_instagram_order_capability.py
 M ai-service/test_instagram_sequential_orders.py
 M ai-service/test_instagram_source_policy.py
 M ai-service/test_order_gateway_characterization.py
 M ai-service/test_product_grounding_flow.py
 M ai-service/test_shared_debounce.py
 M ai-service/test_shared_fallback.py
 M api-gateway/src/main/java/com/smarttijara/conversation/ConversationAiTurnService.java
 M api-gateway/src/main/java/com/smarttijara/conversation/ConversationDTOs.java
 M api-gateway/src/main/java/com/smarttijara/conversation/ConversationMessageRepository.java
 M api-gateway/src/main/java/com/smarttijara/conversation/ConversationService.java
 M api-gateway/src/main/java/com/smarttijara/conversation/InstagramMessagingGateway.java
 M api-gateway/src/main/java/com/smarttijara/instagram/InstagramApiClient.java
 M api-gateway/src/main/java/com/smarttijara/instagram/InstagramInboundClassifier.java
 M api-gateway/src/main/java/com/smarttijara/instagram/InstagramIntegrationService.java
 M api-gateway/src/main/java/com/smarttijara/instagram/InstagramProperties.java
 M api-gateway/src/main/java/com/smarttijara/instagram/InstagramWebhookInbox.java
 M api-gateway/src/main/java/com/smarttijara/order/CheckoutContextService.java
 M api-gateway/src/main/java/com/smarttijara/webhook/InternalChatController.java
 M api-gateway/src/main/resources/application.yml
 M api-gateway/src/test/java/com/smarttijara/conversation/ConversationAiTurnPostgresTest.java
 M api-gateway/src/test/java/com/smarttijara/conversation/ConversationAiTurnServiceTest.java
 M api-gateway/src/test/java/com/smarttijara/conversation/ConversationServiceCustomerTest.java
 M api-gateway/src/test/java/com/smarttijara/instagram/InstagramApiClientTest.java
 M api-gateway/src/test/java/com/smarttijara/instagram/InstagramInboundClassifierTest.java
 M api-gateway/src/test/java/com/smarttijara/instagram/InstagramIntegrationServiceTest.java
 M api-gateway/src/test/java/com/smarttijara/instagram/InstagramWebhookInboxDiagnosticsTest.java
 M api-gateway/src/test/java/com/smarttijara/order/CheckoutContextPostgresTest.java
 M api-gateway/src/test/java/com/smarttijara/webhook/InternalChatControllerTest.java
 M api-gateway/src/test/resources/instagram-login-message-fixtures.json
 M web-widget/app/dashboard/customers/components/ChatBubble.tsx
 M web-widget/app/dashboard/customers/components/conversation-components.module.css
 M web-widget/app/dashboard/customers/page.tsx
 M web-widget/app/dashboard/customers/utils/upsertDeliveryMessage.ts
 M web-widget/lib/api.ts
 M web-widget/tests/channel-page-lifecycle.test.cjs
 M web-widget/tests/instagram-ai-ui.test.cjs
?? AI_ORCHESTRATION_CHECKOUT_FIX_REPORT.md
?? INSTAGRAM_COMMERCE_MEDIA.md
?? ai-service/app/checkout_response_policy.py
?? ai-service/app/instagram_reply.py
?? ai-service/test_backup_tool_contract.py
?? ai-service/test_bounded_tool_continuation.py
?? ai-service/test_checkout_response_policy.py
?? ai-service/test_instagram_media_checkout_delivery.py
?? api-gateway/src/main/java/com/smarttijara/conversation/ConversationMediaRepository.java
?? api-gateway/src/main/java/com/smarttijara/instagram/InstagramMediaUrlPolicy.java
?? api-gateway/src/main/java/com/smarttijara/instagram/InstagramMessageAttachment.java
?? api-gateway/src/main/java/com/smarttijara/instagram/InstagramMessageMediaController.java
?? api-gateway/src/main/java/com/smarttijara/instagram/InstagramMessageMediaService.java
?? api-gateway/src/main/java/com/smarttijara/instagram/InstagramProductImageDelivery.java
?? api-gateway/src/main/java/com/smarttijara/storage/CloudinaryConversationMediaStorage.java
?? api-gateway/src/main/java/com/smarttijara/storage/ConversationMediaStorage.java
?? api-gateway/src/main/resources/db/migration/V46__instagram_outbound_product_images.sql
?? api-gateway/src/main/resources/db/migration/V47__conversation_presented_products.sql
?? api-gateway/src/main/resources/db/migration/V48__instagram_message_media.sql
?? api-gateway/src/test/java/com/smarttijara/instagram/InstagramMediaUrlPolicyTest.java
?? api-gateway/src/test/java/com/smarttijara/instagram/InstagramMessageMediaControllerTest.java
?? api-gateway/src/test/java/com/smarttijara/instagram/InstagramMessageMediaPostgresTest.java
?? api-gateway/src/test/java/com/smarttijara/instagram/InstagramProductImageDeliveryTest.java
?? api-gateway/src/test/java/com/smarttijara/migration/FlywayV48InstagramMessageMediaMigrationTest.java
?? api-gateway/src/test/java/com/smarttijara/storage/
?? web-widget/app/dashboard/customers/components/MessageAttachment.tsx
?? web-widget/tests/instagram-message-media.browser.cjs
?? web-widget/tests/instagram-message-media.test.cjs

--- DIFF STAT ---
 .hippo/hippo.db                                    | Bin 749568 -> 749568 bytes
 ai-service/app/chat_worker.py                      |  30 +-
 ai-service/app/checkout_context.py                 |  53 +-
 ai-service/app/main.py                             | 756 ++++++++++++---------
 ai-service/test_ai_provider_reliability.py         |  11 +-
 .../test_chat_orchestration_characterization.py    |  24 +-
 ai-service/test_checkout_context.py                |  13 +-
 ai-service/test_instagram_order_capability.py      |   9 +
 ai-service/test_instagram_sequential_orders.py     | 101 ++-
 ai-service/test_instagram_source_policy.py         |   5 +-
 ai-service/test_order_gateway_characterization.py  |  11 +-
 ai-service/test_product_grounding_flow.py          |   8 +
 ai-service/test_shared_debounce.py                 |   8 +
 ai-service/test_shared_fallback.py                 |  18 +-
 .../conversation/ConversationAiTurnService.java    |  90 ++-
 .../smarttijara/conversation/ConversationDTOs.java |  10 +-
 .../ConversationMessageRepository.java             |   2 +
 .../conversation/ConversationService.java          |  34 +-
 .../conversation/InstagramMessagingGateway.java    |   2 +
 .../smarttijara/instagram/InstagramApiClient.java  |  11 +-
 .../instagram/InstagramInboundClassifier.java      |  28 +-
 .../instagram/InstagramIntegrationService.java     |  13 +
 .../smarttijara/instagram/InstagramProperties.java |  10 +
 .../instagram/InstagramWebhookInbox.java           |  20 +-
 .../smarttijara/order/CheckoutContextService.java  | 227 +++++--
 .../webhook/InternalChatController.java            |  40 +-
 api-gateway/src/main/resources/application.yml     |   6 +
 .../ConversationAiTurnPostgresTest.java            |  54 ++
 .../ConversationAiTurnServiceTest.java             | 115 ++++
 .../ConversationServiceCustomerTest.java           |  55 ++
 .../instagram/InstagramApiClientTest.java          |  48 ++
 .../instagram/InstagramInboundClassifierTest.java  |  68 ++
 .../instagram/InstagramIntegrationServiceTest.java |  90 +++
 .../InstagramWebhookInboxDiagnosticsTest.java      |  37 +-
 .../order/CheckoutContextPostgresTest.java         | 750 +++++++++++++++++++-
 .../webhook/InternalChatControllerTest.java        |  69 +-
 .../instagram-login-message-fixtures.json          |   2 +-
 .../dashboard/customers/components/ChatBubble.tsx  |  12 +-
 .../components/conversation-components.module.css  |  13 +
 web-widget/app/dashboard/customers/page.tsx        |  12 +-
 .../customers/utils/upsertDeliveryMessage.ts       |  24 +-
 web-widget/lib/api.ts                              |  32 +
 web-widget/tests/channel-page-lifecycle.test.cjs   |  35 +-
 web-widget/tests/instagram-ai-ui.test.cjs          |   1 +
 44 files changed, 2482 insertions(+), 475 deletions(-)
```

Aucun commit, push, déploiement, redémarrage de service métier ni réparation de données de production n'a été effectué. Les conteneurs jetables des tests ont été supprimés.
