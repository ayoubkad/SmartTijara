# Choisir le VPS et le DNS de SmartTijara staging

Relevé du 8 octobre 2026. Aucun serveur acheté/provisionné, aucun DNS modifié. Les tarifs publics dépendent du pays de facturation, des taxes, de l’engagement et de la disponibilité au panier.

## Ressources nécessaires

**VERIFIED** — `docker stats --no-stream` sur les containers locaux existants, sans génération de charge ni lecture de messages. Snapshot complet sans données privées : [RESOURCE_SNAPSHOT.json](RESOURCE_SNAPSHOT.json).

| Service | RAM observée | Plafond staging configuré |
|---|---:|---:|
| Spring Boot | 644 Mio | 1 Gio |
| FastAPI API | 663 Mio | 3 Gio |
| Worker AI | 701 Mio | 3 Gio |
| PostgreSQL | 68 Mio | 2 Gio |
| Redis | 18 Mio | 0,5 Gio |
| Next.js | 69 Mio | 1 Gio |
| Evolution | 488 Mio | 1 Gio |
| Caddy | Pas de conteneur local mesuré | 0,25 Gio |
| **Cœur observé, hors Caddy/OS** | **~2,6 Gio** | **11,75 Gio** |

Ce relevé ponctuel n’est pas un test de charge. Docker local dispose de 10 CPU et 7,75 Gio, architecture aarch64. Le CPU observé était faible ; cela ne mesure ni les pics d’embeddings ni la capacité en conversations simultanées. Les plafonds Compose sont des limites par container, pas des réservations RAM. Le profil monitoring ajoute 0,875 Gio de limites.

E5 est chargé séparément dans l’API et le worker. Les réponses conversationnelles passent actuellement par Gemini distant ; le VPS n’a pas besoin d’un GPU. Deux appels provider simultanés sont configurés, mais cette limite ne borne pas les embeddings. PostgreSQL peut avoir besoin de marge pour index, connexions et requêtes ; Evolution conserve sa propre session staging. Le déploiement initial ne reprend pas Firecrawl/Langfuse/ClickHouse locaux ; Firecrawl hébergé est optionnel. Les builds se font en CI, puis le VPS télécharge les images.

**INFERRED** — dimensionnement proposé :

- **4 vCPU / 8 Go / ~80 Go SSD** : départ économique possible pour tests contrôlés, sans services lourds optionnels. Les pics/startups doivent être mesurés ; les limites cumulées actuelles dépassent cette RAM. Ne pas présenter ce profil comme validé sous charge.
- **4–8 vCPU / 16–24 Go / 160–200 Go NVMe** : choix recommandé pour garder de la marge avec les deux processus IA, PostgreSQL et monitoring. Évite d’optimiser prématurément chaque container.
- **2 vCPU / 4 Go** : trop peu de marge compte tenu des ~2,6 Gio observés, de l’OS et des allocations transitoires.

Le jeu d’images local cœur existant représente environ 8,5 Go non compressés ; garder une ancienne version applicative ajoute environ 6 Go avant partage des couches. Les données, logs et sauvegardes s’ajoutent. Le cache de build local (~66 Go) et les anciennes images de développement ne sont pas à recopier sur le VPS. Prévoir une alerte disque à 75 %, examiner toute hausse soutenue de RAM et les redémarrages/OOM avant augmentation de charge ; ce sont des seuils opérateur proposés, pas des alertes déjà installées.

Les images testées localement sont **ARM64**. Pour le premier VPS, choisir **x86_64/AMD64**, Ubuntu 24.04 LTS, et construire les images Linux AMD64 via CI (platform désormais explicite). Les builds locaux ARM ne valident pas AMD64 : le runner et le serveur devront passer leurs smoke tests. Ne pas acheter un VPS ARM uniquement sur la base du prix avant validation des images/providers.

## Comparaison des offres pertinentes

Les chiffres suivants proviennent de catalogues officiels consultés aujourd’hui, sauf Scaleway dont le tarif officiel indexé a été lisible mais l’ouverture complète de page a échoué. Ils ne constituent pas un devis accepté.

| Offre | CPU / RAM / disque | Prix serveur publié | Usage pour SmartTijara |
|---|---|---:|---|
| **OVHcloud VPS-4, gamme catalogue 2027** | 8 vCores / 24 Go / 200 Go NVMe | **À partir de 19,96 € HT/mois** | Recommandation principale : marge RAM/disque pour un budget modéré ; IPv4 et sauvegarde quotidienne incluses |
| OVHcloud VPS-3 | 6 vCores / 12 Go / 100 Go NVMe | À partir de 10,40 € HT/mois | Variante économique, concurrence limitée ; marge inférieure au profil 16 Go |
| OVHcloud VPS-2 | 4 vCores / 8 Go / 75 Go NVMe | À partir de 7,21 € HT/mois | Essais légers seulement ; disque/RAM à surveiller et pics à valider |
| Hetzner CX43 Europe | 8 vCPU partagés / 16 Go / 160 Go NVMe | 15,99 € HT/mois + 0,50 € IPv4 | Très bon coût théorique ; la page consultée affiche indisponible, confirmer dans la console avant choix |
| Scaleway BASIC3-X4C-16G, PAR-1 | 4 vCPU / 16 Go / stockage facturé séparément | ~86,46 €/mois compute ; IPv4/disque en supplément | Valable si besoin particulier de son écosystème ; coût supérieur pour ce staging |

Sources : [catalogue VPS OVHcloud](https://www.ovhcloud.com/fr/vps/), [CX43 et disponibilité Hetzner](https://www.hetzner.com/cloud/cost-optimized/), [tarifs Hetzner effectifs depuis juin 2026](https://docs.hetzner.com/general/infrastructure-and-availability/price-adjustment/), [IPv4 Hetzner](https://docs.hetzner.com/cloud/servers/overview/), [tarifs instances Scaleway](https://www.scaleway.com/en/pricing/virtual-instances/).

**Recommandation : OVHcloud VPS-4 en région Europe, Ubuntu 24.04 LTS AMD64**, si le devis final conserve ce niveau de prix et si la région est disponible. Le surplus de mémoire est utile à l’architecture existante. Une localisation française/allemande est une option à essayer pour les opérateurs au Maroc ; sa latence n’a pas été mesurée. Vérifier le tarif mensuel sans engagement au panier et éviter un long engagement avant les premiers tests. Hetzner CX43 reste l’alternative si sa disponibilité est confirmée.

Pour CX43, serveur + IPv4 = 16,49 € HT/mois ; avec l’option backup à 20 % du prix serveur, environ 19,69 € HT/mois, avant stockage de sauvegarde hors site. [Facturation des backups Hetzner](https://docs.hetzner.com/cloud/billing/faq/). Pour OVH, la sauvegarde VPS incluse complète le dump PostgreSQL ; elle ne remplace pas un dump restaurable et une copie chiffrée indépendante.

**INFERRED budget** : réserver environ **25–35 €/mois hors taxes et usage Gemini** pour le profil confortable et une marge de sauvegarde externe. Cette enveloppe est une estimation, pas un tarif de stockage vérifié. Le domaine reste un poste séparé si aucun domaine possédé n’est disponible. Les coûts Gemini/Firecrawl/Cloudinary dépendent du compte et des tests réellement lancés.

Un VPS unique est suffisant pour staging ; sa panne peut arrêter toute la stack. La fiabilité pratique vient des readiness, du disque surveillé, des secrets isolés, des backups/restores et du rollback, à vérifier sur le serveur. Aucune haute disponibilité applicative n’est démontrée par ce choix.

## Domaine existant et configuration DNS proposée

**VERIFIED** — `smarttijara.com` existe dans les DNS publics : NS `orbit.dns-parking.com` et `horizon.dns-parking.com`, SOA associé à `dns.hostinger.com`, A/AAAA déjà présents pour le domaine racine. `staging.smarttijara.com` renvoie **NXDOMAIN** via un résolveur public. Le relevé est conservé dans [DNS_AUDIT.json](DNS_AUDIT.json). Un timeout a aussi eu lieu avec le résolveur UDP local ; la réponse NXDOMAIN a été vérifiée séparément via DNS-over-HTTPS.

**NOT VERIFIED ownership** — ces DNS ne prouvent pas que vous détenez le domaine ou contrôlez son compte. Si vous avez accès à sa zone, aucun second domaine n’est nécessaire. Dans la zone DNS actuelle, proposer uniquement :

| Type | Nom | Valeur | TTL |
|---|---|---|---|
| A | `staging` | IPv4 publique confirmée du futur VPS | 300 si accepté, sinon défaut du fournisseur |
| AAAA | `staging` | IPv6 réelle du VPS | Seulement après validation IPv6/firewall/HTTPS |

Ne pas toucher `@`, `www`, MX/TXT ou les nameservers pour cette opération. Aucun besoin de transférer la zone vers Cloudflare : **DNS actuel → Caddy HTTPS direct** suffit et convient au SSE. Si Cloudflare gère ultérieurement la zone, laisser ce record DNS-only au départ. [Création d’un A chez Hostinger](https://support.hostinger.com/en/articles/4468886-how-to-manage-a-records).

Après modification autorisée, vérifier `dig staging.smarttijara.com A`, les records AAAA/CAA et le certificat via `public-smoke.py`. Si une CAA héritée interdit l’autorité ACME de Caddy, préparer sa correction limitée à staging avant application. Le nom doit pointer vers le VPS avant le premier démarrage public de Caddy ; HTTP 80 et HTTPS 443 doivent être accessibles pour ACME et Meta.

Si vous ne contrôlez pas `smarttijara.com`, choisir un domaine détenu par vous, puis un sous-domaine contenant `staging`. Aucune disponibilité de nouveau domaine ni achat n’a été affirmé ou réalisé.

## Préparation déjà réalisée et suite

Compose, Caddy, template de secrets, CI, scripts de release/smoke/rollback/backup et guides sont préparés. Voir [README.md](README.md), [OPERATIONS.md](OPERATIONS.md), [SSH_SETUP.md](SSH_SETUP.md), [INSTAGRAM.md](INSTAGRAM.md) et [REPORT.md](REPORT.md).

**VERIFIED local ARM64** : le build complet FastAPI/worker réussit désormais avec le délai de téléchargement E5 configurable de 3 600 secondes et la vérification offline de 300 secondes. Le modèle final produit un embedding de 768 dimensions sans réseau. Les tests d'export passent et 60 Mio de poids partiels ont survécu à une interruption volontaire ; seuls des poids publics locaux complets, comparés au SHA-256 LFS officiel, ont ensuite amorcé le cache. Un nouveau téléchargement intégral réseau reste **NOT TESTED**. Les jobs CI disposent de 90 minutes. La reprise concerne le même builder local ; les cache mounts ne sont pas conservés par défaut entre runners GitHub. Voir [OPERATIONS.md](OPERATIONS.md) et [AI_BUILD_RESULTS.json](AI_BUILD_RESULTS.json). Les builds AMD64/CI, readiness staging, ACME, pipeline SSH et intégrations réelles restent **NOT TESTED**.

Après votre choix : confirmer l’IP/architecture du VPS, l’accès opérateur sécurisé et le contrôle DNS ; installer Docker ; fournir les secrets sur le serveur et les clés SSH dans GitHub Environment ; déployer le SHA approuvé ; seulement ensuite autoriser la configuration de l’app Meta test et effectuer Instagram/SSE/WhatsApp réels. Aucun webhook Meta existant n’a été modifié.
