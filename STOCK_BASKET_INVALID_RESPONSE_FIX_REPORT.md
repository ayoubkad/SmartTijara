# Stock, continuité du panier et INVALID_RESPONSE — rapport d’implémentation

Workspace : `/Users/ayoubkaddioui/IdeaProjects/SmartTijara`  
HEAD détachée conservée : `ef3633bc98171798a486accf9f05305a59730ce1`.  
Périmètre : correctif local de la demande « OUT_OF_STOCK RECOVERY, CART CONTINUITY AND INVALID_RESPONSE ». Aucun commit, changement de branche, push, déploiement ou redémarrage de service métier.

## A. Root Causes

### Stock : rejet correct, candidat perdu

**Confirmé dans le code et les journaux :**

- À 14:07:23 UTC le 22 octobre 2026, `prepare_checkout` reçoit HTTP 409 / `OUT_OF_STOCK`. C’est un rejet métier légitime, pas une panne fournisseur.
- Java vérifie le stock avant la persistance du devis dans la transaction. Le panier refusé n’est donc pas un nouveau checkout enregistré. Persister ce candidat dans la même transaction refusée ne résoudrait pas sa perte.
- L’adaptateur Python rendait un résultat terminal sans conserver les arguments rejetés dans un état structuré accessible au tour suivant. La conversation récente, limitée à vingt messages, ne constituait pas un panier fiable.
- Le contrat Instagram expose ici une raison générique ; le rejet WhatsApp peut déjà porter le produit et le stock disponible. La lecture existante `get_products_by_ids(..., seller_id, strict=True)` fournit les identités propriétaires, prix et stocks courants, y compris zéro et NULL. Aucun nouvel endpoint n’est nécessaire.

Le stock n’est ni supprimé, ni réécrit, ni automatiquement réduit par ce correctif.

### Continuité : absence d’état sélectionné et confusion avec une commande existante

**Confirmé et reproduit :**

- Les résultats de recherche, les anciennes commandes et le candidat courant n’avaient pas un stockage de panier distinct après un rejet.
- `guard_tool` classait lexicalement « خلي غير » comme modification de commande et pouvait demander de choisir parmi d’anciennes commandes, même pendant la correction d’un panier non confirmé. La distinction structurelle ACTIVE / commande explicitement référencée corrige ce cas sans élargir globalement les droits d’amendement.
- Le fallback WhatsApp `last_product:` pouvait remplacer une correction sans identifiant par le dernier voisin de recherche. Il est désormais ignoré pendant un panier ACTIVE ; seule une pénurie unique autorise la résolution contextuelle sans cible explicite.
- En batch, appliquer la règle lexicale de quantité après fusion transformait une correction d’une ligne en panier de trois lignes et la faisait rejeter comme ambiguë. La correction d’une ligne précède maintenant la fusion. Un candidat complet ACTIVE passe par la revue sémantique complète, sans choisir arbitrairement une ligne.

**Non prouvé pour la sortie exacte de l’incident :** les journaux ne permettent pas d’attribuer chaque produit parasite à un élément précis du prompt. L’absence de panier structuré, le contexte historique disponible et les branches de routage ci-dessus sont prouvés ; une explication détaillée de la décision interne de Gemini resterait une hypothèse.

### INVALID_RESPONSE : succès SDK ≠ sortie applicative utilisable

Pour la requête `79a7ef6d-0cb0-43cb-b983-f9837b514fae`, les journaux montrent un succès SDK d’environ 2640 ms puis INVALID_RESPONSE, premier appel logique, sans outil, fallback fournisseur ou revue sémantique intermédiaire. Les empreintes des modules déployés ont été comparées aux fichiers locaux avant modification.

La branche alors applicable était l’extraction finale : `gemini_response_text_or_none(response)`, puis `if not final_reply: raise ProviderGenerationError("INVALID_RESPONSE")`. Le parseur historique substituait déjà un texte non vide lors de sa réparation ; **un JSON malformé seul n’explique donc pas cette trace**.

Ce qui est prouvé est l’absence de texte terminal extractible pour ce chemin. Le contenu brut, le finish reason et la forme exacte de la réponse n’étaient pas journalisés : impossible d’affirmer « réponse vide », « filtrage », « troncature » ou « thought-only » pour cet incident particulier.

Un autre défaut d’intégration a été vérifié pendant l’implémentation : le Gateway Java puis les contraintes SQL V42/V43 refusaient `DEGRADED / INVALID_RESPONSE`. Sans alignement des deux, la récupération honnête aurait échoué à l’envoi ou à sa persistance.

## B. Before and After

**Avant :**

```text
Panier 2 / 3 / 1 → résolution → prepare_checkout → 409 stock
→ réponse terminale générique → arguments non conservés
→ « sf dire ghire 2kg » → historique / anciennes commandes / dernier produit
→ clarification globale ou panier incomplet
```

**Après :**

```text
Claim de source propriétaire + révision CAS
→ candidat résolu et revu → stockage non autorisant ACTIVE
→ prepare_checkout ou contrat WhatsApp existant
→ 409 → lecture de stock propriétaire fraîche → pénurie ciblée, panier conservé
→ correction explicite de la ligne dates → fusion 2 / 2 / 1
→ résolution complète et revue de couverture
→ validation backend de tous les prix et stocks
→ Instagram : nouveau récapitulatif canonique, puis confirmation fraîche
→ WhatsApp : contrat de confirmation existant et une soumission
```

Pour les tests de l’incident, le backend recalcule **590 MAD**. Python n’utilise pas ce montant comme autorité et ne calcule aucun nouveau total de commande.

Une sortie fournisseur invalide passe désormais par un rejet diagnostiqué puis une réponse locale `DEGRADED / INVALID_RESPONSE`, sans rappeler le modèle ou un outil déjà exécuté.

## C. Cart Recovery

### État et propriété

`/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/pending_basket.py:148` implémente un candidat Redis court, distinct d’un checkout autorisé.

La clé est cloisonnée par vendeur, conversation, canal et empreinte du participant, plus intégration Instagram ou epoch WhatsApp. Les sources incluent identifiants de messages et timestamps ; le batch est ordonné. Sans identité/source suffisante, aucun ancien panier n’est lu : le chemin historique reste stateless, sans nouvelle autorisation.

L’état contient version, révision, statut, lignes sélectionnées, livraison, pénuries et empreintes des sources. Limites : vingt lignes, quantités entières 1–99, 65 536 octets maximum, trente minutes de TTL, deux cents empreintes de sources. Le prix éventuellement proposé reste un candidat non fiable, jamais un devis accepté.

Claim, sauvegarde et fermeture emploient un CAS Lua. Un replay, une source plus ancienne ou de même timestamp, une écriture issue d’un modèle dépassé ou un état malformé ne peut remplacer l’état courant. Un contrôle CAS précède les mutations métier. Une panne du cache pour une source propriétaire exploitable échoue prudemment avant modèle ou POST métier.

### Cycle de vie

| État | Comportement |
|---|---|
| EMPTY | Source revendiquée, aucun panier sélectionné enregistré. |
| ACTIVE | Candidat résolu et revu ; lignes intactes conservées lors d’une correction partielle. |
| PREPARED | Récapitulatif canonique obtenu ; aucune permission de créer une commande. |
| CANCELLED | Candidat effacé, tombstone contre la résurrection pendant le même tour. |
| COMPLETED | Candidat effacé après résultat confirmé ; une source ultérieure repart indépendamment sur EMPTY. |
| UNKNOWN | Résultat d’une soumission incertain ; pas de réactivation ni de nouvelle soumission aveugle. Peut être vide après expiration préalable du cache. |

Après une modification reconnue par la revue canonique existante, PREPARED peut redevenir candidat ACTIVE ; cela ne réutilise jamais l’ancienne approbation. Un rejet explicite annule le candidat. Un reçu Instagram CONSUMED validé peut résoudre UNKNOWN en COMPLETED sans nouvel appel de création.

Les champs de livraison déjà présents sont conservés sous la même propriété. Lorsqu’un outil propose un panier résolu mais qu’un champ manque, le candidat peut être retenu avant la question ciblée, sans appeler le backend de préparation. Du texte libre sans proposition de panier sélectionné ne devient pas automatiquement une ligne enregistrée.

`update_basket` est proposé uniquement lorsqu’un panier ACTIVE existe. Il permet quantité, retrait, remplacement, annulation ou abandon au profit d’un achat indépendant. Une substitution exige une identité vendeur fraîche ; une cible ambiguë ne modifie rien. Un achat indépendant abandonne l’ancien candidat sans recycler sa confirmation.

### Stock et reprise

La réponse de pénurie nomme uniquement des produits sélectionnés retrouvés dans le catalogue propriétaire, distingue zéro de stock inconnu et précise que le stock sera revérifié. Elle n’affirme une conservation que si la sauvegarde a réussi. Les réponses locales sont bornées à 950 octets UTF-8.

Une correction ne change ni stock ni commande existante. Toutes les lignes, dont les lignes inchangées, repassent par les validations normales. Une perte de stock lors de la soumission canonique peut également restaurer un candidat ACTIVE, même si le cache antérieur a expiré.

## D. INVALID_RESPONSE

`/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/model_response.py:82` inspecte les réponses SDK et dictionnaires avant tout dispatch. Le contenu natif et ses signatures de pensée restent conservés dans l’historique d’outils.

Sont distingués par raisons fixes : candidats absents ou multiples, contenu/parts absent, texte absent, contenu caché sans sortie utilisable, sortie bloquée ou tronquée, partie non supportée, appel mal formé, arguments non JSON ou non finis, identifiant d’appel invalide, JSON malformé et schéma terminal incorrect. Les parts inertes historiques sont tolérées seulement si une vraie sortie valide existe ; une collection entièrement vide reste invalide.

Un JSON terminal doit porter un `reply_text` non vide et des métadonnées correctement typées. Pas de réparation de JSON, d’alias métier inventé ou d’argument tronqué accepté comme succès. La prose informative non JSON reste compatible. Un appel d’outil avec texte suit la priorité outil, jamais deux opérations parallèles implicites.

`/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/main.py:3570` journalise uniquement raisons énumérées, compteurs, présence de texte et état de fin normalisé. Aucun prompt, téléphone, adresse, réponse brute, secret ou corps d’erreur fournisseur n’est ajouté au diagnostic.

La récupération dans `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/main.py:3994` :
- conserve le candidat valide ;
- rend un texte technique local honnête, sans récapitulatif inventé, reçu, média ou affirmation de commande ;
- conserve la catégorie INVALID_RESPONSE jusqu’au worker et au Gateway ;
- n’ajoute aucun retry fournisseur et ne rejoue aucun outil ;
- laisse les résultats métier typés et récapitulatifs canoniques terminaux : ils ne sont pas remplacés par une continuation générative.

La revue sémantique reste active. Un veto ou un budget épuisé termine prudemment ; il ne devient pas une autorisation ou une commande réussie.

## E. Files Changed

Inventaire de **cette mission**, et non attribution de tout le working tree.

### Production

| Fichier | Modification |
|---|---|
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/main.py:3475` | Intégration de l’état propriétaire, fusion, pénuries, outil local de modification, frontières canoniques, validation de sortie et récupération bornée. |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/pending_basket.py:148` | Nouveau stockage candidat Redis, propriété, sources, CAS, TTL et cycle de vie. |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/basket_recovery.py:127` | Nouveaux helpers purs de fusion, correction, contexte et réponse factuelle. |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/model_response.py:82` | Inspection stricte SDK/dictionnaire et enveloppe terminale. |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/conversation_intent.py:88` | Distinction ciblée entre panier ACTIVE et amendement d’une commande explicitement référencée. |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/checkout_response_policy.py:139` | Panier courant structuré transmis à la revue de couverture, pas filtré comme une fausse ligne d’historique. Ce fichier existait déjà dans le working tree. |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/app/chat_worker.py:1008` | Timestamp source WhatsApp single et catégorie diagnostique INVALID_RESPONSE ; pas de changement de transport. |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/java/com/smarttijara/conversation/AiReplyMetadata.java:9` | Extension de la liste fermée des réponses dégradées honnêtes. |
| `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/main/resources/db/migration/V49__invalid_response_ai_generation_outcome.sql:1` | Extension minimale des deux contraintes existantes de métadonnées. Aucune table, colonne ou ligne métier ajoutée/modifiée. |

### Tests

- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_basket_recovery.py:1` — fusion et éditions sûres, ambiguïtés, stock et limites UTF-8.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_pending_basket.py:1` — propriété, sources, TTL, révisions, replay et tombstones.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_model_response_validation.py:1` — inspection et schémas stricts.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_invalid_response_recovery.py:1` — trois chemins de chat, langues, conservation et absence de replay.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_stock_basket_recovery.py:1` — incident complet, corrections partielles, retrait, substitution, annulation, races, stock zéro/NULL, annulation du POST, panne de cache et CAS Lua sur Redis jetable.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_shared_fallback.py:1` — workers Instagram et WhatsApp single/batch pour la nouvelle catégorie, en gardant les catégories antérieures.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_order_gateway_characterization.py:1` — attentes exactes du rafraîchissement de stock, sans réduire les assertions d’appel métier unique.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/ai-service/test_product_grounding_flow.py:1` — isolation de la nouvelle dépendance Redis via le vrai store et un double mémoire ; assertions métier préservées.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/order/CheckoutContextPostgresTest.java:1304` — trois scénarios transactionnels de reprise, total 590, confirmation fraîche et rollback.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/conversation/AiReplyMetadataTest.java:1` — liste fermée des catégories.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/conversation/ConversationAiTurnPostgresTest.java:1` — persistance et envoi dégradé Instagram.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/webhook/InternalChatControllerTest.java:1` — contrat dégradé WhatsApp.
- `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway/src/test/java/com/smarttijara/migration/FlywayV49InvalidResponseMetadataMigrationTest.java:1` — upgrade V48→V49, conservation des lignes/checksums et refus des métadonnées non autorisées.

Ce rapport est le seul nouvel artefact documentaire de la mission. Les autres fichiers sales, dont les modifications UI, médias et CheckoutContextService déjà présentes, sont conservés sans être réattribués à ce correctif.

## F. Cross-Channel Compatibility

| Chemin | Contrat conservé |
|---|---|
| Instagram | Source/integration propriétaires, prepare_checkout canonique, suivi SENT, confirmation fraîche, UNCLEAR et achat séquentiel ; aucune soumission par simple cache ou sortie du modèle. |
| WhatsApp single | Identité téléphone et epoch existants, confirmation stricte du même outil, une soumission normale ; timestamp transmis au cache candidat. |
| WhatsApp batch | Ordre chronologique et multimodalité conservés ; correction partielle avant fusion et revue complète. Pas de review_checkout Instagram imposée. |

Les tests de média, pièces jointes, réutilisation du téléphone et produit présenté restent inclus dans les suites existantes. Evolution, Meta, Cloudinary et le dashboard ne sont pas modifiés par cette mission.

## G. Security and Transaction Safety

- Le cache est une mémoire de sélection, jamais une approbation. Les identités/quantités/prix proposés repassent par les contrôles backend.
- Aucun état de commande, permission READY, source de confirmation, stock ou montant serveur n’est construit à partir du cache.
- Les mutations explicites d’une ancienne commande avec référence CMD restent sur le chemin d’amendement existant. Une proposition modèle d’amendement sans référence explicite pendant un panier ACTIVE reçoit une clarification ciblée.
- Une sauvegarde CAS obsolète empêche le POST suivant. Le CAS n’est cependant pas une transaction distribuée Redis+HTTP ; les verrous de lane et les vérifications source/epoch/idempotence du Gateway restent indispensables.
- Une soumission au résultat ambigu passe en UNKNOWN. Une annulation pendant le POST conserve aussi UNKNOWN en best effort, avec nettoyage borné à 250 ms puis propagation de l’annulation ; aucune nouvelle tentative métier n’est lancée.
- Les tests Java vérifient absence de commande, déduction ou notification après rejet, puis une seule création après résumé effectivement envoyé et confirmation fraîche ; une nouvelle baisse de stock annule toutes les lignes et la réservation de notification.
- `OrderService`, ses transactions, la déduction de stock, l’idempotence et les transports de notification ne sont pas modifiés. Les commandes CMD-000092 et CMD-000093 n’ont fait l’objet d’aucune écriture.
- Aucun test n’a écrit dans PostgreSQL/Redis métier existants. Aucune réponse brute ou donnée client n’a été ajoutée aux diagnostics.

**Pourquoi V49 est nécessaire :** V43 n’accepte que trois catégories dégradées. Une quatrième catégorie honnête échouerait même après modification Java. V49 étend seulement ces deux contraintes ; elle ne stocke pas le panier en SQL et ne modifie pas les migrations déjà appliquées.

## H. Tests Executed

### Python — résultat final

**1 131 réussis, 84 ignorés, zéro échec**, dernière exécution en **43,23 s**.

Commande réellement exécutée :

```sh
sh /private/tmp/smarttijara-basket-recovery-python-final-run.sh
```

Journal : `/private/tmp/smarttijara-basket-recovery-python-final-verified.log`.

Le runner lance un conteneur jetable `smarttijara-fastapi:latest` avec `--network none --read-only`, code monté en lecture seule, `/tmp` temporaire, dépendances pytest installées depuis les wheels locales et un garde interdisant les connexions sauf aux Redis enfants jetables explicitement reconnus. Le conftest de seed PostgreSQL métier est désactivé avec `--noconftest`.

Invocation pytest interne :

```sh
python -m pytest --noconftest -p pytest_asyncio.plugin -p no:cacheprovider \
  -q -rs --tb=short --show-capture=no --disable-warnings \
  test_bounded_tool_continuation.py test_checkout_response_policy.py \
  test_backup_tool_contract.py test_chat_orchestration_characterization.py \
  test_checkout_context.py test_instagram_order_capability.py \
  test_instagram_sequential_orders.py test_order_gateway_characterization.py \
  test_product_grounding_resolution.py test_product_grounding_flow.py \
  test_ai_provider_reliability.py test_instagram_media_checkout_delivery.py \
  test_instagram_source_policy.py test_catalog_retrieval.py test_catalog_search.py \
  test_shared_debounce.py test_shared_fallback.py test_model_response_validation.py \
  test_invalid_response_recovery.py test_pending_basket.py test_basket_recovery.py \
  test_stock_basket_recovery.py
```

Le garde `smarttijara_orchestration_test_guard` est importé avant pytest par le runner ; ne pas remplacer ce lancement par une exécution utilisant le conftest métier.

Les **84 skips** sont les comparaisons différentielles historiques sans snapshot Phase 2 (`SMARTTIJARA_CHAT_REFERENCE_MAIN` absent), pas des scénarios nouveaux ignorés. Les tests synthétiques de caractérisation correspondants disponibles restent exécutés.

Les nouveaux tests purs comptent 62 helpers, 49 store et 32 validation ; la récupération de sortie invalide comporte 68 cas. Les cas de stock couvrent notamment les six familles de langues sur les trois chemins, l’historique parasite, les fragments, le cache vide avant READY et les appels interrompus. Les deux nouveaux cas Redis réels exécutent EVAL/CAS/TTL et l’effacement après finalisation dans un processus isolé, sans dépendre du Redis applicatif.

### Java — résultat final

Dans `/Users/ayoubkaddioui/IdeaProjects/SmartTijara/api-gateway` :

```sh
mvn -q -Dtest=CheckoutContextPostgresTest,OrderServiceTest,OrderItemPreparationServiceTest,SellerOrderNotificationPostgresTest,ConversationAiTurnServiceTest,ConversationAiTurnPostgresTest,AiReplyMetadataTest,InternalChatControllerTest,FlywayV49InvalidResponseMetadataMigrationTest test
```

**499 tests réussis, zéro échec, erreur ou skip.** Décompte des XML Surefire :

| Suite | Tests |
|---|---:|
| CheckoutContextPostgresTest | 257 |
| OrderServiceTest | 50 |
| OrderItemPreparationServiceTest | 12 |
| SellerOrderNotificationPostgresTest | 33 |
| ConversationAiTurnServiceTest | 33 |
| ConversationAiTurnPostgresTest | 47 |
| AiReplyMetadataTest | 18 |
| InternalChatControllerTest | 46 |
| FlywayV49InvalidResponseMetadataMigrationTest | 3 |

Journal : `/private/tmp/smarttijara-basket-recovery-java-final-verified.log`. Les écritures PostgreSQL sont limitées aux conteneurs Testcontainers jetables ; les fournisseurs et transports sont simulés.

Les premières exécutions rouges ont permis de reproduire perte du panier, routage Darija vers amendement, oubli du panier dans la revue, incompatibilité de parts inertes historiques et fixtures nécessitant l’isolation du nouveau cache. Ces défauts/fixtures ont été corrigés ; les totaux ci-dessus viennent des dernières exécutions, sans addition de runs intermédiaires.

`git diff --check` est également sans erreur. Pas de test live Gemini/Meta/Evolution, d’achat réel, de capture dashboard ou de déploiement.

## I. Performance

- Limites inchangées : trois appels logiques modèle, trois recherches distinctes, vingt appels d’outil maximum par réponse et deadline configurée à 55 s.
- Une correction partielle directe utilise l’appel conversationnel puis la revue de panier existante : pas de classifieur supplémentaire obligatoire.
- Une édition par update_basket peut utiliser une continuation supplémentaire, toujours dans le plafond de trois. En cas de budget insuffisant : terminaison prudente, état candidat conservé, aucun outil métier spéculatif.
- INVALID_RESPONSE ne déclenche aucun nouveau retry. Les règles existantes de retry transitoire fournisseur restent inchangées.
- Coût ajouté : quelques GET/CAS Redis bornés par tour propriétaire et une lecture catalogue stricte après rejet de stock. Pas de nouvel endpoint ni de requête par ligne.
- La sauvegarde de résultat incertain sur annulation a un budget de nettoyage de 250 ms ; elle ne relance pas le fournisseur et ne change pas la durée autorisée des appels modèle.
- Aucun benchmark de latence production n’a été réalisé ; la durée des tests locaux n’est pas une mesure de performance client.

## J. Remaining Risks

1. La réponse fournisseur exacte de l’incident n’est pas disponible. Le nouveau diagnostic différencie les prochaines occurrences sans journaliser le contenu sensible ; il ne reconstitue pas rétroactivement le finish reason.
2. L’interprétation multilingue reste proposée par le modèle et contrôlée par la revue existante. Les tests déterministes prouvent l’orchestration avec décisions simulées, pas la qualité de toutes les futures formulations Gemini.
3. Le candidat est éphémère : après TTL ou sans sources fiables, pas de reconstruction indiscriminée depuis les commandes historiques. Une clarification peut alors être nécessaire.
4. UNKNOWN WhatsApp exige vérification par le vendeur ou expiration après inactivité ; des nouveaux messages prolongent le TTL et restent bloqués prudemment. Instagram peut se réconcilier avec un reçu CONSUMED valide. Aucun endpoint de réparation automatique n’est ajouté.
5. Redis ne peut fournir une atomicité avec le POST métier. Une indisponibilité pendant la sauvegarde UNKNOWN reste un risque de perte de mémoire ; les contrôles backend existants restent l’autorité. La panne d’un cache propriétaire lisible comme indisponible interdit désormais le chemin métier ; les anciens appelants sans source exploitable ne bénéficient pas de la nouvelle continuité.
6. La normalisation de cache est limitée à vingt identités et quantités 1–99. Des doublons identiques peuvent être agrégés sans changer le payload HTTP ; une représentation ambiguë ne supprime jamais silencieusement des lignes.
7. Les dictionnaires fournisseur peuvent porter des variantes snake_case/camelCase ; les sorties réelles normalisées utilisent l’une des représentations. Des alias simultanés contradictoires ne sont pas une forme observée de l’incident et ne sont pas un mécanisme de confiance métier.
8. **Ordre de déploiement futur indispensable : Gateway acceptant la catégorie + V49 avant l’AI Service qui l’émet.** V49 prend les verrous nécessaires au remplacement/validation des contraintes ; planifier ce passage selon la taille des tables. Aucune migration métier n’a été appliquée ici.
9. Les 84 comparaisons historiques sans snapshot et les validations live restent non exécutées. Les résultats historiques 854 Python / 427 Java ne sont pas réutilisés comme preuve actuelle.

## K. Git Review

HEAD détachée inchangée. Aucun chemin déjà sale n’a été supprimé de l’état Git.

Le snapshot disponible `/private/tmp/smarttijara-basket-recovery-baseline.fXXP4v` compte 45 fichiers suivis modifiés et 31 non suivis, avec un diff suivi de +2736/−476. Il a été capturé **après le démarrage de certains agents** : plusieurs nouveaux fichiers de cette mission y figuraient déjà. Il ne constitue donc pas une photographie propre avant toute intervention, et une simple différence de status sous-compterait ce correctif. L’inventaire E attribue explicitement les changements de cette mission.

État final : **48 fichiers suivis modifiés et 38 non suivis, rapport inclus**. Le diff suivi global est **+3093/−533** ; il inclut beaucoup de travaux antérieurs et exclut les fichiers non suivis. Les changements frontend, média, migrations V46–V48 et .hippo sont préexistants à cette mission et ne sont pas présentés comme des modifications de ce correctif.

Pour les fichiers intégrés après ce snapshot : main.py +297/−37 ; checkout_response_policy.py +4/−1 ; chat_worker.py +2/−1. Ces deltas sont informatifs, pas une attribution exhaustive de tout le travail des agents.

### git diff --stat

```text
.hippo/hippo.db                                    |  Bin 749568 -> 749568 bytes
 ai-service/app/chat_worker.py                      |   33 +-
 ai-service/app/checkout_context.py                 |   53 +-
 ai-service/app/conversation_intent.py              |    4 +-
 ai-service/app/main.py                             | 1062 +++++++++++++-------
 ai-service/app/model_response.py                   |  187 +++-
 ai-service/test_ai_provider_reliability.py         |   11 +-
 .../test_chat_orchestration_characterization.py    |   24 +-
 ai-service/test_checkout_context.py                |   13 +-
 ai-service/test_instagram_order_capability.py      |    9 +
 ai-service/test_instagram_sequential_orders.py     |  101 +-
 ai-service/test_instagram_source_policy.py         |    5 +-
 ai-service/test_order_gateway_characterization.py  |   16 +-
 ai-service/test_product_grounding_flow.py          |   11 +
 ai-service/test_shared_debounce.py                 |    8 +
 ai-service/test_shared_fallback.py                 |   62 +-
 .../smarttijara/conversation/AiReplyMetadata.java  |    6 +-
 .../conversation/ConversationAiTurnService.java    |   90 +-
 .../smarttijara/conversation/ConversationDTOs.java |   10 +-
 .../ConversationMessageRepository.java             |    2 +
 .../conversation/ConversationService.java          |   34 +-
 .../conversation/InstagramMessagingGateway.java    |    2 +
 .../smarttijara/instagram/InstagramApiClient.java  |   11 +-
 .../instagram/InstagramInboundClassifier.java      |   28 +-
 .../instagram/InstagramIntegrationService.java     |   13 +
 .../smarttijara/instagram/InstagramProperties.java |   10 +
 .../instagram/InstagramWebhookInbox.java           |   20 +-
 .../smarttijara/order/CheckoutContextService.java  |  227 ++++-
 .../webhook/InternalChatController.java            |   40 +-
 api-gateway/src/main/resources/application.yml     |    6 +
 .../conversation/AiReplyMetadataTest.java          |    7 +-
 .../ConversationAiTurnPostgresTest.java            |   68 +-
 .../ConversationAiTurnServiceTest.java             |  115 +++
 .../ConversationServiceCustomerTest.java           |   55 +
 .../instagram/InstagramApiClientTest.java          |   48 +
 .../instagram/InstagramInboundClassifierTest.java  |   68 ++
 .../instagram/InstagramIntegrationServiceTest.java |   90 ++
 .../InstagramWebhookInboxDiagnosticsTest.java      |   37 +-
 .../order/CheckoutContextPostgresTest.java         |  824 ++++++++++++++-
 .../webhook/InternalChatControllerTest.java        |   85 +-
 .../instagram-login-message-fixtures.json          |    2 +-
 .../dashboard/customers/components/ChatBubble.tsx  |   12 +-
 .../components/conversation-components.module.css  |   13 +
 web-widget/app/dashboard/customers/page.tsx        |   12 +-
 .../customers/utils/upsertDeliveryMessage.ts       |   24 +-
 web-widget/lib/api.ts                              |   32 +
 web-widget/tests/channel-page-lifecycle.test.cjs   |   35 +-
 web-widget/tests/instagram-ai-ui.test.cjs          |    1 +
 48 files changed, 3093 insertions(+), 533 deletions(-)
```

### git status --short

```text
M .hippo/hippo.db
 M ai-service/app/chat_worker.py
 M ai-service/app/checkout_context.py
 M ai-service/app/conversation_intent.py
 M ai-service/app/main.py
 M ai-service/app/model_response.py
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
 M api-gateway/src/main/java/com/smarttijara/conversation/AiReplyMetadata.java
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
 M api-gateway/src/test/java/com/smarttijara/conversation/AiReplyMetadataTest.java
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
?? STOCK_BASKET_INVALID_RESPONSE_FIX_REPORT.md
?? ai-service/app/basket_recovery.py
?? ai-service/app/checkout_response_policy.py
?? ai-service/app/instagram_reply.py
?? ai-service/app/pending_basket.py
?? ai-service/test_backup_tool_contract.py
?? ai-service/test_basket_recovery.py
?? ai-service/test_bounded_tool_continuation.py
?? ai-service/test_checkout_response_policy.py
?? ai-service/test_instagram_media_checkout_delivery.py
?? ai-service/test_invalid_response_recovery.py
?? ai-service/test_model_response_validation.py
?? ai-service/test_pending_basket.py
?? ai-service/test_stock_basket_recovery.py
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
?? api-gateway/src/main/resources/db/migration/V49__invalid_response_ai_generation_outcome.sql
?? api-gateway/src/test/java/com/smarttijara/instagram/InstagramMediaUrlPolicyTest.java
?? api-gateway/src/test/java/com/smarttijara/instagram/InstagramMessageMediaControllerTest.java
?? api-gateway/src/test/java/com/smarttijara/instagram/InstagramMessageMediaPostgresTest.java
?? api-gateway/src/test/java/com/smarttijara/instagram/InstagramProductImageDeliveryTest.java
?? api-gateway/src/test/java/com/smarttijara/migration/FlywayV48InstagramMessageMediaMigrationTest.java
?? api-gateway/src/test/java/com/smarttijara/migration/FlywayV49InvalidResponseMetadataMigrationTest.java
?? api-gateway/src/test/java/com/smarttijara/storage/
?? web-widget/app/dashboard/customers/components/MessageAttachment.tsx
?? web-widget/tests/instagram-message-media.browser.cjs
?? web-widget/tests/instagram-message-media.test.cjs
```

Les résultats restent non commités pour revue. Aucun service ni schéma métier existant n’a été déployé ou modifié pendant les tests.

