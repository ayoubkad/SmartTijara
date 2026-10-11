# Préparer le VPS et un accès SSH sécurisé

**IMPLEMENTED BUT NOT DEPLOYED** — procédure à exécuter manuellement après choix d’un VPS staging neuf, Ubuntu 24.04 LTS AMD64. Aucune de ces commandes de provisionnement n’a été exécutée sur un serveur. Les noms `ops` et `stdeploy` sont proposés. Conserver l’accès console du fournisseur et la session initiale jusqu’à validation d’une seconde connexion.

## Clé opérateur, sur votre ordinateur

Créer une clé dédiée avec une passphrase demandée par `ssh-keygen`. Si le chemin existe, choisir un autre nom ; ne pas écraser une clé existante.

```bash
mkdir -p "$HOME/.ssh"
chmod 700 "$HOME/.ssh"
test ! -e "$HOME/.ssh/smarttijara_staging_ed25519"
ssh-keygen -t ed25519 -a 100 -f "$HOME/.ssh/smarttijara_staging_ed25519" -C "smarttijara-staging-ops"
```

Importer uniquement le fichier `.pub` dans le panneau du VPS. Le fichier sans `.pub` reste privé sur votre ordinateur ; ne pas le coller dans le chat, Git ou les logs. Le compte fournisseur doit être protégé par MFA. Dans sa console authentifiée, relever l’empreinte de la clé **hôte** :

```bash
ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub
```

Comparer cette empreinte à celle affichée lors de la première connexion SSH à l’IP fournie. Accepter seulement si elles correspondent. `ssh-keyscan` seul n’authentifie pas un serveur ; aucune instruction ne désactive `StrictHostKeyChecking`.

## Compte opérateur, dans la console initiale du VPS

Avec le compte initial disposant de sudo (ou en root, retirer `sudo`) :

```bash
sudo adduser ops
sudo usermod -aG sudo ops
sudo install -d -o ops -g ops -m 700 /home/ops/.ssh
sudo nano /home/ops/.ssh/authorized_keys
sudo chown ops:ops /home/ops/.ssh/authorized_keys
sudo chmod 600 /home/ops/.ssh/authorized_keys
```

Dans `authorized_keys`, mettre seulement la clé publique dédiée de l’opérateur. Le mot de passe du compte peut servir à sudo ; les connexions SSH par mot de passe seront désactivées. Depuis un second terminal de votre ordinateur, tester avec la vraie IP confirmée :

```bash
ssh -o IdentitiesOnly=yes -i "$HOME/.ssh/smarttijara_staging_ed25519" ops@IP_VPS_CONFIRME
```

Vérifier que `sudo -v` fonctionne, puis installer Docker depuis son dépôt officiel. Procédure pour Ubuntu **24.04 noble AMD64** :

```bash
sudo apt-get update
sudo apt-get install -y ca-certificates curl
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
sudo tee /etc/apt/sources.list.d/docker.sources > /dev/null <<'DOCKER_REPO'
Types: deb
URIs: https://download.docker.com/linux/ubuntu
Suites: noble
Components: stable
Architectures: amd64
Signed-By: /etc/apt/keyrings/docker.asc
DOCKER_REPO
sudo apt-get update
sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo systemctl enable --now docker
sudo docker version
sudo docker compose version
```

Source et prérequis/conflits de paquets : [installation Docker Ubuntu](https://docs.docker.com/engine/install/ubuntu/). Ne pas exécuter cette procédure sur un hôte production existant ou une autre distribution sans adaptation. Ne pas exposer le socket/API Docker TCP sur Internet.

## Compte de release et dossiers protégés

Créer un compte séparé sur ce VPS dédié :

```bash
sudo adduser --disabled-password --gecos "Staging release" stdeploy
sudo usermod -aG docker stdeploy
sudo install -d -o stdeploy -g stdeploy -m 700 /home/stdeploy/.ssh
sudo nano /home/stdeploy/.ssh/authorized_keys
sudo chown stdeploy:stdeploy /home/stdeploy/.ssh/authorized_keys
sudo chmod 600 /home/stdeploy/.ssh/authorized_keys
sudo install -d -o stdeploy -g stdeploy -m 700 /opt/smarttijara-staging
sudo install -d -o stdeploy -g stdeploy -m 700 /opt/smarttijara-staging/releases /opt/smarttijara-staging/state
sudo install -d -o root -g stdeploy -m 750 /etc/smarttijara
```

**Le groupe Docker confère des pouvoirs équivalents à root** : `stdeploy` n’est pas un compte sans privilèges. Sa clé et l’environnement GitHub sont donc des accès administratifs au VPS staging uniquement. Ne pas leur donner accès à un autre serveur. [Privilèges Docker](https://docs.docker.com/engine/install/linux-postinstall).

Générer une deuxième clé dédiée à CI, différente de la clé opérateur ; la clé non interactive n’a pas de passphrase car le workflow actuel utilise un fichier SSH. La conserver uniquement dans un gestionnaire de secrets et le secret GitHub Environment `STAGING_SSH_PRIVATE_KEY`. Sa clé publique va dans le fichier de `stdeploy`, préfixée par `restrict` pour interdire PTY, agent/X11 et port forwarding tout en permettant les commandes release/SFTP. Si le runner possède une sortie IP fixe, ajouter `from="IP_CI_FIXE/32"`. Ne pas partager une clé admin personnelle avec CI.

Pour un futur pipeline automatisé, préciser d’abord l’accès réseau du runner. Les runners GitHub hébergés ordinaires n’ont pas une IP de sortie fixe garantie : une allowlist SSH limitée à votre IP bloque aussi leur connexion. Au départ, garder CI pour build/push et effectuer le déploiement depuis le poste opérateur autorisé ; pour activer le job SSH, prévoir un runner à sortie fixe ou un chemin VPN contrôlé. Aucune ouverture automatique de port ni installation de runner sur le VPS n’est réalisée par cette tâche.

Créer le fichier runtime seulement s’il n’existe pas :

```bash
if ! sudo test -e /etc/smarttijara/staging.env; then
  sudo install -o stdeploy -g stdeploy -m 600 /dev/null /etc/smarttijara/staging.env
fi
sudoedit /etc/smarttijara/staging.env
```

Y copier les **noms** et valeurs non secrètes du template `.env.staging.example`, puis renseigner les valeurs staging depuis votre gestionnaire de secrets. Ne pas copier le `.env` local. Ne pas afficher le fichier, utiliser `set -x` ou imprimer `docker compose config`. Un fichier vide/incomplet échoue volontairement à la validation.

Secrets requis : mots de passe indépendants PostgreSQL/Redis, JWT, secret interne, clé Evolution et secret de webhook Evolution, clé Gemini. Pour PostgreSQL/Redis utiliser des valeurs aléatoires hexadécimales de longueur ≥32 ; les six secrets doivent être distincts. Pour Meta, laisser `IG_ENABLED=false` jusqu’au choix d’une app test et à l’autorisation des callbacks ; l’activation nécessite App ID/secret/version/verify token/clé de chiffrement Base64 32 octets. Cloudinary/Google/Firecrawl sont séparés et optionnels selon les fonctionnalités testées. Grafana nécessite un mot de passe fort si le monitoring est activé. Ne pas modifier ensuite un mot de passe DB ou une clé de chiffrement sans procédure de rotation adaptée aux données existantes.

## Durcir SSH après test de connexion

Créer une configuration dédiée sur le VPS neuf. Son préfixe `00-` aide à appliquer les valeurs avant d’éventuels fragments cloud-init ; les options effectives doivent toujours être vérifiées.

```bash
sudo tee /etc/ssh/sshd_config.d/00-smarttijara-staging.conf > /dev/null <<'SSH_CONFIG'
PubkeyAuthentication yes
AuthenticationMethods publickey
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
AllowUsers ops stdeploy
MaxAuthTries 3
X11Forwarding no
AllowAgentForwarding no
SSH_CONFIG
sudo /usr/sbin/sshd -t
sudo /usr/sbin/sshd -T | awk '/^(pubkeyauthentication|authenticationmethods|passwordauthentication|kbdinteractiveauthentication|permitrootlogin|allowusers) /'
sudo systemctl reload ssh
```

Source des directives : [manuel OpenSSH](https://man.openbsd.org/sshd_config). Si `sshd -t` échoue ou les valeurs effectives diffèrent, corriger avant reload. Tester à nouveau `ops` avec sa clé dans un autre terminal et garder la console ouverte. Le port reste 22 ; les restrictions de clé CI ne bloquent pas les tunnels de monitoring de l’opérateur.

Exemple de profil **local** à ajouter dans `~/.ssh/config`, en remplaçant l’IP et le chemin par les valeurs confirmées :

```sshconfig
Host smarttijara-staging
    HostName IP_VPS_CONFIRME
    User ops
    IdentityFile ~/.ssh/smarttijara_staging_ed25519
    IdentitiesOnly yes
    StrictHostKeyChecking yes
    ForwardAgent no
    ServerAliveInterval 30
    ServerAliveCountMax 3
```

La clé hôte doit déjà avoir été vérifiée/enregistrée pour cette IP. Ensuite `ssh smarttijara-staging` et `ssh -L 9090:127.0.0.1:9090 -L 3001:127.0.0.1:3001 smarttijara-staging` permettent l’exploitation privée.

## Firewall et CI

Au firewall fournisseur lorsqu’il permet un filtrage entrant complet : TCP 22 depuis IP opérateur/VPN et sortie CI fixe autorisée ; TCP 80/443 public ; refuser les autres entrées. Même politique IPv6 si activé. Sur le VPS Ubuntu, avec le vrai CIDR et la session de secours encore ouverte :

```bash
sudo ufw default deny incoming
sudo ufw default allow outgoing
sudo ufw allow from CIDR_OPERATEUR_CONFIRME to any port 22 proto tcp
sudo ufw allow 80/tcp
sudo ufw allow 443/tcp
sudo ufw enable
sudo ufw status verbose
```

Autoriser le CIDR CI séparément uniquement lorsqu’il est défini. Installer `ufw` s’il manque. Docker peut contourner le filtrage UFW pour les ports publiés : la garantie principale est de **ne publier que Caddy** et de vérifier le filtrage fournisseur/ports depuis l’extérieur. [Docker et firewalls](https://docs.docker.com/engine/network/packet-filtering-firewalls/).

Configurer GitHub Environment `staging`, reviewers/branches autorisés, secrets `STAGING_SSH_HOST`, `STAGING_SSH_USER=stdeploy`, `STAGING_SSH_PRIVATE_KEY`, `STAGING_SSH_KNOWN_HOSTS`. Ce dernier contient la ligne known_hosts de la vraie IP/hostname **après** comparaison hors bande de son empreinte, pas un scan accepté aveuglément. Variable de dépôt `STAGING_PUBLIC_ORIGIN=https://HOSTNAME_CONFIRME`. Le VPS doit avoir une authentification GHCR de lecture limitée aux images nécessaires ; fournir son token via stdin interactif/gestionnaire de secrets, jamais comme argument affiché ou dans Git.

À vérifier après installation : `uname -m` doit indiquer x86_64, Docker/Compose fonctionnent sous `stdeploy`, le fichier env est mode 600, seuls les ports attendus répondent, la clé host est épinglée, puis validation/release et tests publics décrits dans [OPERATIONS.md](OPERATIONS.md). Tous ces contrôles distants restent **NOT TESTED**.
