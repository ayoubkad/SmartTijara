# Instagram : commerce et médias

## Périmètre

Implémentation réalisée dans `/Users/ayoubkaddioui/IdeaProjects/SmartTijara`, sur le checkout détaché `ef3633bc`.
Evolution, l’onboarding, les webhooks et les transports médias WhatsApp ne sont pas modifiés.
La création de commande, le stock et la notification vendeur réutilisent les services transactionnels existants.
L’identité Instagram reste `(seller_id, integration_id, provider_external_id)` ; le téléphone saisi est une coordonnée de livraison.

## Checkout, image produit et reçu

- La préparation d’un nouvel achat utilise les preuves textuelles sémantiques persistées, même avec un aperçu téléphone `UNKNOWN_EVENT` ou un média dans le lot.
- Toutes les sources revendiquées restent disponibles pour l’historique et la déduplication.
- Un lot ambigu ou contenant un média non interprété ne remplace pas une confirmation textuelle explicite postérieure au récapitulatif `SENT`.
- Les rejets conservent `CHECKOUT_NEW_PURCHASE_REQUIRED`, avec un sous-motif de diagnostic sans texte client ni coordonnées.
- La réponse Instagram peut transporter `productId`, `mediaUrl`, `mediaType=image` ; Java revérifie le propriétaire, la couverture courante et le binaire distant avant l’envoi.
- Le payload Meta utilise `message.attachment` au singulier. Seul un `message_id` non vide permet de conclure à `SENT` ; un rejet ou timeout termine en `FAILED`, sans retry aveugle.
- L’historique de l’image utilise le descriptif serveur du catalogue ; la mémoire Python n’est actualisée qu’après l’acceptation effective du Gateway.
- Un `orderId` permet au Gateway de reconstruire le reçu depuis la commande confirmée du vendeur et de la conversation : vrai `#CMD-...`, total exact et devise `MAD`.
- Le checkout consommé, le stock, la commande et la réservation unique de notification restent atomiques. Les livraisons sont post-commit ; leur échec ne recrée pas la commande.
- La notification vendeur conserve `origin_channel=INSTAGRAM`, `notification_channel=WHATSAPP` et l’infrastructure existante.

## Médias entrants : persistance et sécurité

La migration `V48__instagram_message_media.sql` ajoute les descripteurs de l’inbox, les attachments et la file durable de suppressions. Les migrations V46/V47 déjà déployées sont conservées avec leurs checksums originaux, sans réparation de l’historique ni suppression de données.
Le webhook conserve sa vérification HMAC sur les octets bruts avant parsing, puis persiste les descripteurs avant l’ACK, sans téléchargement dans cette transaction.
Le texte est conservé indépendamment des pièces jointes ; au maximum 20 descripteurs sont admis.
Les locateurs Meta sont chiffrés en base et ne font partie ni du DTO public ni des logs.

Le worker réserve un travail avec un bail de deux minutes, puis télécharge et téléverse hors transaction SQL.
La résolution autorise au maximum trois tentatives et clôture les baux épuisés ; les mises à jour sont clôturées par propriétaire de bail.
Chaque tentative utilise une référence de stockage distincte, afin qu’un ancien worker ne puisse écraser le résultat d’un nouveau bail.

La politique média impose :

- HTTPS sans identifiants, port 443 et domaines Meta/CDN explicitement autorisés ; sortie catalogue limitée à Cloudinary.
- Résolution DNS contrôlée, rejet des adresses privées/réservées IPv4 et IPv6, puis connexion épinglée sur les adresses validées.
- Aucune redirection ni retry HTTP automatique ; timeout borné et contrôle des octets réellement lus.
- JPEG ou PNG uniquement, cohérence MIME/magic bytes, dimensions bornées et décodage réel de l’image.
- Limites maximales de 8 000 000 octets et 40 000 000 pixels, configurables uniquement à la baisse.

Les DM sont stockés dans Cloudinary avec `type=authenticated`, et non comme des ressources publiques.
Un média `READY` est archivé et affichable, **pas visuellement interprété par l’IA** : les réponses continuent à demander une clarification honnête si nécessaire.
Audio, vidéo, partage et autres types non gérés restent explicites, sans faux résultat de vision.

## Contrat Dashboard et accès

Les messages REST/SSE conservent leur contrat existant et ajoutent deux champs optionnels :

- `attachments` : liste ordonnée d’objets contenant identifiant, position, type, statut, métadonnées sûres et révision.
- `mediaRevision` : révision agrégée permettant de fusionner une actualisation média sans changer le texte ou la chronologie.

| Statut | Affichage |
| --- | --- |
| `PENDING`, `PROCESSING` | Chargement explicite |
| `READY` | Miniature bornée et agrandissement accessible au clavier |
| `UNSUPPORTED` | Pièce jointe non prise en charge |
| `FAILED` | Échec de récupération |
| `EXPIRED` | Image non conservée |

`GET /api/conversations/{conversationId}/attachments/{attachmentId}/access` exige le vendeur authentifié.
L’appartenance est héritée du message parent et contrôlée en base, jamais acceptée depuis un `sellerId` fourni par le navigateur.
La réponse `{url, expiresAt}` porte `Cache-Control: no-store` ; absence/étranger : 404, média indisponible/expiré : 410.
L’accès signé aux DM est temporaire et ne dépasse pas leur date de rétention ; les images catalogue restent des ressources catalogue publiques validées.
Le Dashboard ne reçoit aucune URL Meta brute et ne passe pas les DM à l’optimiseur d’images Next.
Une URL de lecture expirée se renouvelle uniquement par l’action explicite « Recharger l’image ».
La modale gère focus, fermeture Échap et retour au bouton ; une révision SSE ne rétrograde jamais `SENT`/`FAILED` en `SENDING`.

## Rétention et exploitation

L’expiration passe l’attachment à `EXPIRED`, publie la nouvelle révision et inscrit l’objet privé dans `conversation_media_deletions`.
Les suppressions en cascade inscrivent aussi les références privées dans cette file, via un trigger.
La suppression Cloudinary s’effectue hors transaction ; un échec conserve le travail durable pour une tentative ultérieure.
Les objets encore référencés et les couvertures publiques du catalogue ne sont pas supprimés par cette purge.

| Variable | Défaut | Effet |
| --- | --- | --- |
| `IG_ENABLED` | `false` | Activation globale Instagram |
| `IG_MEDIA_ENABLED` | `true` | Archivage et envoi d’images Instagram |
| `IG_MEDIA_MAX_BYTES` | `8000000` | Taille binaire maximale |
| `IG_MEDIA_MAX_PIXELS` | `40000000` | Nombre maximal de pixels |
| `IG_MEDIA_TIMEOUT_SECONDS` | `15` | Budget téléchargement/validation, maximum 30 s |
| `IG_MEDIA_RETENTION_DAYS` | `90` | Rétention, de 1 à 365 jours |
| `IG_MEDIA_ACCESS_SECONDS` | `300` | Durée d’accès, de 1 à 900 s |

Ces valeurs proviennent de `api-gateway/src/main/resources/application.yml` et sont validées au démarrage.
Désactiver Instagram ou ses médias arrête aussi le worker de résolution/purge ; sa file persistante reprend à la réactivation.
Les identifiants d’intégration, le chiffrement et Cloudinary utilisent la configuration existante ; aucun secret n’est documenté ici.

## Preuves de validation du 21 octobre 2026

- Frontend : `node --test web-widget/tests/*.test.cjs` : **155 tests réussis**, puis `npm --prefix web-widget run typecheck`, `lint` et `build` réussis.
- QA Chrome synthétique desktop/mobile : image entrante/sortante, transition SSE, rechargement, accès authentifié, focus/Échap et absence de débordement validés ; aucune requête externe réelle.
- Python : **752 tests distincts réussis en une passe ciblée de 18 modules**, sans skip, incluant les six modules demandés, 65 nouveaux tests média/reçu et les modules communs/WhatsApp sélectionnés.
- Harnais temporaire : `/tmp/smarttijara-python-isolated-validation.py`, invoqué depuis `ai-service` par `venv_311/bin/python -B /tmp/smarttijara-python-isolated-validation.py` avec les 12 modules supplémentaires explicites.
- Ce harnais appelle `pytest.main` : il ne s’agit pas d’un lancement global de pytest. Les six fichiers obligatoires seuls ont aussi réussi : **290 tests** ; ces nombres ne s’additionnent pas.
- PostgreSQL/pgvector et Redis jetables, migrations appliquées avant les tests, modèles/fournisseurs simulés et garde socket/DNS : **527 connexions locales, zéro tentative externe** dans la passe finale.
- Conteneurs et serveur QA supprimés après vérification ; artefact TypeScript généré restauré. Logs : `/tmp/smarttijara-python-isolated-whatsapp-tests.log` et `/tmp/smarttijara-frontend-*.log`.
- Captures locales : `/var/folders/m3/xg32v4316935ml9889k76lwr0000gn/T/smarttijara-instagram-message-media/desktop.png`, `mobile.png`, `mobile-fullscreen.png` dans le même répertoire.
- Java PostgreSQL : **273 tests réussis**, dont les cinq suites imposées (213 tests), les tours IA, 12 tests médias/baux/rétention/suppression durable et trois tests de migration V47 vers V48. Base jetable, fournisseurs simulés ; l’adaptateur HTTP Python appelle uniquement le Gateway local de test. Le reçu est aussi testé depuis un checkout réellement consommé : montant remisé exact, envoi accepté ou timeout ambigu, aucun doublon de commande/stock/notification.
- Java unitaire/non-régression : **527 tests réussis sur 20 suites**, dont les trois suites imposées, les contrôles SSRF/stockage/accès et les contrats WhatsApp/Evolution/commandes partagés ; aucun échec ni skip.
- Environnement Java disponible : Temurin 23.0.2, compilation cible Java 21 définie par le projet ; une exécution sous JDK 21 n’a pas été effectuée ici.
- La validation Java de l’adaptateur exige `-Dsmarttijara.adapter.python=/chemin/absolu/venv_311/bin/python -Dsmarttijara.adapter.root=/chemin/absolu/SmartTijara` en complément de la commande Maven demandée.
- Les migrations Python ont précédé l’ajout final du ledger de purge ; les tests Java PostgreSQL valident le schéma média complet. La compatibilité avec V46/V47 déjà déployées est couverte par `FlywayV48InstagramMessageMediaMigrationTest`.
- Avertissements préexistants : dépréciation OpenTelemetry et racine Next inférée entre deux lockfiles.

Les tests utilisent des fournisseurs simulés : ils ne prouvent pas une réception réelle sur un compte Instagram ni l’acceptation Cloudinary/Meta en production.
Une recette autorisée sur comptes de test reste nécessaire pour vérifier permissions, tokens, fenêtre de réponse et livraison réelle, sans réutiliser une base métier pour pytest.

## Compatibilité avec la base déjà déployée

Le démarrage Docker du 21 octobre a révélé que la base possédait déjà `V46__instagram_outbound_product_images.sql` et `V47__conversation_presented_products.sql`, appliquées les 13 et 20 octobre. La nouvelle migration média ne peut donc pas réutiliser le numéro 46.
Les scripts historiques exacts ont été récupérés dans les anciennes images locales, sans consulter ni changer de branche. Leurs checksums restent respectivement `-808056111` et `-1664853737` ; le nouveau schéma média est uniquement ajouté en V48.
La mise à niveau V47 vers V48 et une installation vierge passent en PostgreSQL jetable, sans `flyway repair`, modification de l’historique, backfill des anciens messages ou suppression de volumes.
Après reconstruction de l’image, relancer seulement l’API avec `docker compose up -d --no-deps api-gateway` permet à Flyway d’appliquer V48 normalement.
Vérification effectuée : l’image Java 21 a été reconstruite, les migrations historiques ont été validées, V48 a été appliquée normalement et `smarttijara_api_gateway` est redevenu `running/healthy`. PostgreSQL et ses volumes n’ont pas été redémarrés ou supprimés. Les 273 tests PostgreSQL ciblés passent aussi après ce changement.
