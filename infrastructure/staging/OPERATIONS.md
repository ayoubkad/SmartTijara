# Exploitation staging

Choix VPS/DNS dans `VPS_SELECTION.md`, préparation SSH dans `SSH_SETUP.md`. Ces commandes nécessitent les vrais accès et un fichier staging rempli. Aucune ne vise la production. Depuis la racine d'une release :

```bash
export STAGING_ENV_FILE=/etc/smarttijara/staging.env
export STAGING_STATE_DIR=/opt/smarttijara-staging/state
scripts/staging/staging.sh validate
scripts/staging/staging.sh status
scripts/staging/staging.sh deploy
scripts/staging/staging.sh smoke
```

`deploy` peut recevoir trois références complètes (`API_IMAGE AI_IMAGE WEB_IMAGE`) avec SHA complet ou digest. Sans arguments, celles du fichier env sont utilisées. Les images sont téléchargées avant changement, PostgreSQL/Redis démarrent, une archive pré-migration est créée, puis Compose attend la readiness et les smoke tests. Flyway s'exécute au démarrage du gateway. L'index vectoriel attend ce gateway sain, et Python attend l'index. Aucun `down`, `--volumes`, `prune` ou reset n'est utilisé lors d'un déploiement normal. `up --remove-orphans` retire seulement le conteneur d'un service absent du fichier Compose, dont l'ancien `fastapi-worker`, avant le démarrage du conteneur unique `fastapi`. Les volumes restent en place.

Les manifestes `current.images.env` et `previous.images.env` enregistrent les versions déployées dans le dossier d'état protégé. Un lock bloque les déploiements concurrents ; si un processus est interrompu brutalement, vérifier son PID puis retirer seulement le lock devenu obsolète. Un échec de smoke reste un échec, sans rollback automatique de schéma. La première sauvegarde peut être une base sans migrations : elle ne restaure pas un environnement applicatif connu bon.

## Build de release

Depuis un checkout committé et propre, avec les trois images taggées par le SHA exact de `git HEAD` dans le fichier staging (le build refuse les autres tags et les références digest) :

```bash
scripts/staging/staging.sh build
```

Les Dockerfiles Java, Python et frontend sont réutilisés. Java ne requiert plus un cache `.m2-repository` ignoré de Git ; le curl runtime est installé pour ses sondes. Les Dockerignore excluent `.env`, caches et environnements Python. Next reçoit son URL publique au **build** ; un changement d'origine exige une nouvelle image frontend. La base Python reste `python:3.11-slim`, sans épinglage d'une ancienne base pour réutiliser son cache. Les tags de base, dépendances transitives et PyTorch ne sont pas tous verrouillés par digest/révision : aucun build bit pour bit identique n'est promis. Privilégier les digests testés pour les releases.

L'ancien téléchargement E5 a atteint son plafond de 600 secondes avec exit 124. La correction prépare la même révision `d128750597153bb5987e10b1c3493a34e5a4502a` avec un délai par défaut de **3 600 secondes**, configurable via le build arg `EMBEDDING_MODEL_DOWNLOAD_TIMEOUT_SECONDS`. Le helper indique la taille du cache et le temps écoulé toutes les 30 secondes. Le cache BuildKit `smarttijara-e5-cache`, monté avec `sharing=locked`, est partagé entre les builds API et worker : les téléchargements complets et partiels peuvent être réutilisés après interruption **dans le même builder local**, tant que son cache n'est pas supprimé. Le verrou évite deux téléchargements concurrents dans ce cache. [Cache mounts Docker](https://docs.docker.com/build/cache/optimize/#use-cache-mounts).

Seul le snapshot public E5 épinglé et ses marqueurs de fichiers absents sont exportés vers l'image ; les liens des poids sont déréférencés, sans exporter les téléchargements partiels ni les credentials Hugging Face. Une vérification séparée, limitée à **300 secondes**, charge cet export avec `HF_HUB_OFFLINE=1` et `local_files_only=True`, puis vérifie un embedding de dimension 768. Le runtime reçoit ce cache sous `/home/appuser/.cache/huggingface`, avec `HF_HOME` et la même révision. **VERIFIED local ARM64** : `docker compose --progress plain build fastapi fastapi-worker` a réussi avec les délais par défaut. Les deux images partagent les mêmes couches de fichiers. Le modèle de l'image finale a été chargé et un embedding normalisé de dimension 768 a été produit dans un container `--network none`, avec l'utilisateur applicatif UID 1000. Le test d'interruption volontaire à 90 secondes a laissé 60 Mio de poids partiels dans le même cache. Pour terminer le build, seuls les poids publics complets de l'image locale existante ont ensuite été importés après comparaison SHA-256 avec les métadonnées LFS officielles. Cette preuve utilise donc un cache amorcé ; elle ne valide pas un nouveau téléchargement complet sur le réseau actuel. Résultats agrégés : [AI_BUILD_RESULTS.json](AI_BUILD_RESULTS.json).

Pour reconstruire les images du Compose local sans redémarrer les containers :

```bash
docker compose --progress plain build fastapi fastapi-worker
```

Les jobs de build CI disposent maintenant de **90 minutes**. Le cache de couches d'un build réussi peut être exporté vers GitHub Actions ; les **cache mounts** contenant un téléchargement interrompu ne sont pas préservés par défaut entre runners GitHub distincts. La reprise locale ne constitue donc pas une garantie de reprise entre deux exécutions CI. [Limite documentée des cache mounts GitHub Actions](https://docs.docker.com/build/ci/github-actions/cache/#cache-mounts). Le workflow de release staging construit désormais les images en linux/arm64 natif sur `ubuntu-24.04-arm`, sans QEMU. Leur exécution réelle sur GitHub et la readiness du conteneur unique `fastapi` (`AI_SERVICE_ROLE=all`) contre les dépendances staging restent **NOT TESTED**. Un build réussi sur ce runner, puis une readiness réelle de ce conteneur, restent obligatoires avant le déploiement.

## CI/CD

`.github/workflows/ci.yml` réutilise Maven verify, Python 3.11 pytest/flake8, frontend lint/typecheck/build et les tests Node existants. Les migrations SQL du job Python utilisent `ON_ERROR_STOP`. Le test nullable-phone PostgreSQL est activé sur la base jetable CI. Le job Docker construit les trois images et lance seulement le cœur privé de staging avec valeurs synthétiques ; son nettoyage de volumes est réservé au runner jetable.

Le workflow `Staging release` est manuel (`workflow_dispatch`, SHA complet). Il vérifie qu'une exécution CI de ce **même commit** du dépôt a réussi, construit trois images GHCR, puis déploie par SSH sous `environment: staging`. La protection effective dépend des reviewers et branch rules GitHub configurés par l'administrateur. La production n'a pas de job.

Prérequis GitHub : variable de dépôt `STAGING_PUBLIC_ORIGIN` contenant le hostname HTTPS choisi, puis secrets d'environnement `STAGING_SSH_HOST`, `STAGING_SSH_USER`, `STAGING_SSH_PRIVATE_KEY`, `STAGING_SSH_KNOWN_HOSTS`. La clé hôte doit être vérifiée hors bande ; pas de `StrictHostKeyChecking=no`. La clé SSH et les accès GHCR doivent viser seulement le VPS staging. Le secret runtime reste sur le serveur, pas dans les archives CI.

Le workflow extrait une archive de configuration dans `/opt/smarttijara-staging/releases/<SHA>` et utilise `/etc/smarttijara/staging.env` ainsi que `/opt/smarttijara-staging/state`. Les commandes GitHub Actions n'ont pas été exécutées sur GitHub pour ce patch non committé.

## Logs et supervision

Les sorties peuvent être sensibles même en accès privé ; ne pas publier de logs bruts dans le chat. Commandes à exécuter **sur le serveur staging**, en privé :

```bash
docker compose --project-name smarttijara-staging --env-file "$STAGING_ENV_FILE" -f docker-compose.staging.yml logs --tail=100 api-gateway fastapi caddy
docker stats --no-stream
```

Pour Prometheus/Grafana, activer le profil dans le fichier env et utiliser SSH forwarding vers 9090/3001. Ne pas publier leurs ports ni leurs endpoints par Caddy. Les règles copiées ne constituent pas une preuve de notifications opérationnelles ; examiner targets/alertes sur le VPS.

## Rollback applicatif

Relire les nouvelles migrations, vérifier la compatibilité des anciennes images avec le schéma actuel, puis :

```bash
scripts/staging/staging.sh rollback --schema-compatible
```

Ou fournir explicitement les trois images connues bonnes après ce flag. Le rollback ne met à jour que le gateway, le conteneur unique `fastapi` (API et workers) et le frontend, puis exécute les smoke tests ; base, Redis, fichiers Evolution et autres volumes sont conservés. Il n'annule pas les migrations Flyway. Ce flag matérialise la revue opérateur, ce n'est pas une preuve automatique de compatibilité. Si une migration a échoué, conserver l'archive et les logs privés, diagnostiquer le schéma, préférer une migration corrective compatible. Ne pas utiliser `flyway repair` aveuglément ni supprimer l'historique. Restaurer dans une nouvelle base et valider avant toute bascule de données ; ce dernier geste exige une revue explicite.

## Sauvegardes et restauration

```bash
scripts/staging/backup.sh
scripts/staging/restore-test.sh /chemin/protege/postgres-YYYYMMDDTHHMMSSZ.dump
```

Archive PostgreSQL custom (`pg_dump --format=custom --no-owner --no-acl`) et manifeste de nombre de tables utilisateur, permissions 600, dossiers 700. Les erreurs restent dans un fichier privé. `restore-test.sh` crée un conteneur pgvector aléatoire sans réseau ni ports, restaure avec `pg_restore --exit-on-error`, vérifie un schéma non vide et le manifeste s'il est présent, puis supprime uniquement ce conteneur et son volume jetable. Il ne restaure jamais dans la base staging existante.

Une restauration réelle avec données synthétiques et extension vector a été effectuée pendant cette tâche. Cela ne prouve ni une sauvegarde réelle staging, ni la rétention externe, ni la reprise métier complète. Programmer au minimum une sauvegarde quotidienne sur le VPS, copie chiffrée hors serveur avec rétention définie, et restauration régulière. Le cron, la destination chiffrée et la rétention ne sont pas provisionnés sans choix d'infrastructure. Redis AOF et volumes Evolution persistent entre releases ; inclure ces volumes, les clés de chiffrement et les certificats Caddy dans le plan de reprise. Aucun fichier upload local applicatif n'a été identifié dans les chemins inspectés ; ne pas ignorer des stockages ajoutés ultérieurement.

## Validation publique

```bash
python3 scripts/staging/public-smoke.py https://HOSTNAME-STAGING-CONFIRME
python3 scripts/staging/public-smoke.py https://HOSTNAME-STAGING-CONFIRME --jwt-file /chemin/protege/jwt-test --seconds 150
```

La sonde vérifie DNS/TLS/health, puis headers SSE et heartbeats progressifs si un JWT de compte test est fourni. Elle n'imprime ni token ni payload et n'établit aucune performance UI. Comparer les temps d'origine et publics, provoquer une interruption contrôlée dans le navigateur, et vérifier son retour à l'état autoritaire sans doublons. Voir `INSTAGRAM.md` pour les tests Meta et WhatsApp.
