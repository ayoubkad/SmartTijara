# Instagram et WhatsApp sur staging

## État observé

**VERIFIED** : accès Meta MCP à l'application SmartTijara `833060056537726` avec rôle administrateur. `list_subscriptions` a retourné une liste vide. Ce résultat ne démontre pas l'absence d'un callback Instagram Login configuré dans une autre surface de l'application. Le callback actuellement visible dans le code/env utilise le Quick Tunnel ; le GET/POST de Meta réel n'a pas été relancé pendant cette tâche. Aucun réglage Meta n'a été changé.

Le rapport utilisateur décrit une ancienne chaîne réussie DM → webhook HMAC → DB → worker → réponse Meta → réception. Cela reste une preuve historique déclarée par l'utilisateur, pas un nouveau test live effectué ici. Les suites actuelles vérifient HMAC, compte connecté/token valide, ownership, doublons, echoes, AI turn claims et tenant isolation avec mocks et PostgreSQL jetable.

## Préparer l'isolation avant changement externe

1. Identifier dans le tableau de bord Meta le produit exact **Instagram API with Instagram Login**, le callback réellement actif et les champs abonnés. Ne pas extrapoler les capacités d'une liste Graph générique vide.
2. Préférer une application séparée en mode développement/test avec rôle et compte professionnel Instagram de test autorisés. Confirmer les possibilités/limitations de callbacks de ce produit dans le dashboard et la documentation officielle actuelle ; ne pas supposer plusieurs callbacks indépendants sur la même application.
3. Si un app unique est imposé, documenter le routage et la séparation des comptes avant proposition. Ne pas remplacer le callback qui fonctionne pour un autre environnement. La tâche n'autorise aucun changement Meta sans approbation explicite du changement concret.
4. Remplir `IG_APP_ID`, `IG_APP_SECRET`, `IG_GRAPH_API_VERSION`, `IG_WEBHOOK_VERIFY_TOKEN` et `IG_ENCRYPTION_KEY` dans le fichier staging privé. La clé d'encryption Base64 représente 32 octets. Les variables frontend/OAuth sont dérivées du hostname stable. `IG_APP_SECRET` reste le secret HMAC utilisé par le verifier actuel ; ne pas substituer un secret d'un autre produit.
5. Proposer pour l'application de test uniquement : callback `https://<hostname-confirmé>/api/integrations/instagram/webhook`, redirect OAuth `https://<hostname-confirmé>/api/integrations/instagram/callback`, settings `https://<hostname-confirmé>/dashboard/settings`. Obtenir l'autorisation avant de sauvegarder ces réglages externes.

Caddy laisse le webhook exact accessible sans page de login et limite sa taille à 1 MiB. Les autres URLs nécessitent IP opérateur/VPN et sécurité applicative. Une redirection OAuth est faite par le navigateur de l'opérateur ; l'allowlist doit comprendre son IP. Aucune exception globale `/api/*` n'est créée pour Meta.

## Vérification GET puis POST

GET : utiliser `hub.mode=subscribe`, le verify token staging et un challenge numérique. La réponse attendue est ce challenge brut en HTTP 200. Mauvais token/mode doit être refusé. Ne pas imprimer l'URL complète avec token dans les logs ou le chat.

POST : envoyer un test depuis la surface Meta de l'application de test ou un vrai DM depuis un compte autorisé. Vérifier séparément la réception HTTP, l'acceptation HMAC, l'inbox persistée puis son traitement. Un POST non signé doit être 403 ; un challenge réussi ne valide pas le POST.

Les logs sécurité ajoutés conservent des métadonnées, les métriques sont bornées. Ne pas inspecter/imprimer le contenu des messages ni tokens du store pour prouver la chaîne. Les traces utilisent le request ID généré ; les requêtes DB de validation peuvent relever statuts et compteurs uniquement dans l'environnement test.

## Critères du test live

| Étape | Preuve requise | État de cette tâche |
|---|---|---|
| DNS/HTTPS staging | Hostname confirmé, certificat valide | BLOCKED |
| GET challenge | Challenge brut reçu au hostname stable | NOT TESTED |
| POST réel | Livraison Meta et HMAC accepté | NOT TESTED |
| Persistance/ownership/dedup | Statuts DB isolés et compte attendu | TESTED WITH MOCKS / PostgreSQL jetable |
| Worker/modèle | Trace d'un turn de test, pas de prompt dans les logs | NOT TESTED live |
| Meta outbound | HTTP accepté et ID de message, sans imprimer token | NOT TESTED live |
| Réception physique | Message visible sur le compte destinataire test | NOT TESTED |
| Echo | Aucun nouveau turn ou réponse pour l'echo du bot | TESTED WITH MOCKS |
| Dashboard SSE | Heure réception navigateur et rendu mesurés | NOT TESTED navigateur |

Le code existant évite les retries automatiques d'un envoi Instagram ambigu pour limiter les réponses doubles. Ne pas modifier cela en redémarrant un provider ou en rejouant aveuglément la DLQ. Le replay SSE borné n'est pas le replay d'une commande outbound.

## Régression WhatsApp et reprise

Utiliser une instance Evolution indépendante et un numéro/session test autorisé. Valider connexion/QR, réception d'un message, conversation, worker, commande et prise en charge humaine. Evolution cible le gateway interne ; aucun port Evolution ou webhook WhatsApp n'est public. Une session locale/prod existante ne doit pas être copiée dans les volumes staging.

Sur données synthétiques seulement : redémarrer API puis worker, tester interruption Redis, duplicate delivery Meta et timeout provider. Vérifier les statuts AI turn/inbox, l'absence de renvoi double et le nettoyage des abonnés. Les tests unitaires/PostgreSQL couvrent des cas de doublon et d'envoi ambigu ; aucune régression WhatsApp live ou panne d'un provider réel n'a été effectuée.

Limite connue conservée : le consumer ingestion relit son propre pending mais n'a pas de reclaim d'un ancien consumer aléatoire. Une reprise d'import interrompu nécessite diagnostic contrôlé ; cette tâche ne modifie pas ce workflow métier. Le chat worker a déjà XAUTOCLAIM, retries bornés et DLQ. Readiness vérifie maintenant que chat, guardian et ingestion tâches sont effectivement vivantes, ainsi que Redis/PostgreSQL ; cela ne garantit pas qu'un provider distant accepte les requêtes.

Les futurs enrichissements Instagram (médias, contexte client, lien contenu-produit et notifications vendeur) restent hors périmètre. L'erreur historique `phone=None` est une incompatibilité applicative déjà corrigée dans le checkout ; l'ID Instagram n'est jamais converti en numéro de téléphone.
