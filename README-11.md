# Déployer le Gateway avec Identity et Financial Coach

## Architecture constatée

Le projet est un API Gateway **Spring Boot 4 / Spring Cloud Gateway WebFlux**, en Java 21. Il écoute sur `SERVER_PORT` (8080 par défaut). Le fichier `docker-stack.yml` publie uniquement le port 8080 du Gateway ; Identity, Financial Coach et Redis ne publient aucun port vers l'hôte. Le réseau Swarm partagé est l'overlay externe `gateway`.

| Chemin entrant | Destination | Chemin transmis |
|---|---|---|
| `POST /users/register`, `POST /users/login`, `/users/**`, `/kyc/**` | `http://identity-service:8081` | inchangé |
| `/api/users/**`, `/api/auth/**`, `/api/kyc/**` (routes historiques) | Identity | `/api` retiré |
| `/.well-known/jwks.json` | Identity | inchangé, GET public |
| `/api/v1/coach/**` | `http://financial-coach-service:8082` | inchangé |
| `/api/accounts/**`, `/api/payments/**`, `/api/notifications/**` | routes historiques configurées séparément | `/api` retiré |

Le Gateway a déjà une sécurité Resource Server : il vérifie RS256 et `iss` en utilisant le JWKS public, puis impose maintenant aussi `aud=financial-coach-service`. Il ne reçoit ni ne contient la clé privée. Le header `Authorization: Bearer ...` est transmis tel quel au service aval. Le rôle signé dans `role` accepte les formes `USER`/`ROLE_USER` et `ADMIN`/`ROLE_ADMIN`; les routes Coach exigent `ROLE_USER`. Les chemins `/actuator/**` exigent `ROLE_ADMIN`. La sonde non sensible `/healthz` est publique pour Docker/Swarm. `sub` est l'e-mail : le Gateway ne le traite pas comme un UUID; son header d'identité éventuel `X-User-Id` vient du claim `userId`.

## Images et informations à confirmer

Ce dépôt ne contient pas les Dockerfiles ni les images d'Identity et Financial Coach, et leurs dépendances applicatives ne sont pas connues. Il ne leur invente donc ni image, ni variables de base de données, ni healthcheck. Avant le déploiement, confirmez auprès de leurs équipes :

- les images immuables à déployer et l'accès de tous les nœuds au registre ;
- qu'elles écoutent sur `0.0.0.0:8081` et `0.0.0.0:8082`, que leurs noms DNS/alias sur le réseau sont `identity-service` et `financial-coach-service`, et qu'elles sont connectées à l'overlay `gateway` ;
- les routes Identity exactes, la disponibilité de `/.well-known/jwks.json`, et que les tokens destinés au Coach portent bien l'issuer `identity-service`, l'audience `financial-coach-service`, RS256, `userId` UUID, `role`, `status` et `sub` e-mail ;
- les variables, bases de données, secrets et procédures de readiness requises par ces deux services.

Déployez-les depuis leurs fichiers/équipes avec l'overlay externe suivant. `expose:` est facultatif en Swarm ; ne configurez pas de `ports:` pour leurs ports applicatifs.

```yaml
networks:
  gateway:
    external: true
    name: gateway

services:
  identity-service:
    image: registry.example.invalid/demo/identity:1.0.0 # exemple fictif, à remplacer
    expose:
      - "8081"
    networks:
      gateway:
        aliases:
          - identity-service
  financial-coach-service:
    image: registry.example.invalid/demo/financial-coach:1.0.0 # exemple fictif, à remplacer
    expose:
      - "8082"
    networks:
      gateway:
        aliases:
          - financial-coach-service
```

Si les équipes conservent leurs services dans une autre stack, vérifiez que les alias DNS ci-dessus sont effectivement résolus depuis le réseau. Les noms et les URLs du Gateway doivent correspondre au DNS réel.

## Variables de configuration

`src/main/resources/application.yml` et `.env.example` décrivent les options. Les valeurs d'exemple sont fictives et ne sont pas des secrets. Principales variables :

| Variable | Exemple | Utilité |
|---|---|---|
| `SERVER_PORT` | `8080` | Port d'écoute du Gateway |
| `IDENTITY_SERVICE_URL` | `http://identity-service:8081` | Base URL Identity |
| `FINANCIAL_COACH_SERVICE_URL` | `http://financial-coach-service:8082` | Base URL Financial Coach |
| `JWKS_URI` | `http://identity-service:8081/.well-known/jwks.json` | JWKS public Identity |
| `JWT_ISSUER` | `identity-service` | Claim `iss` exigé |
| `JWT_AUDIENCE` | `financial-coach-service` | Audience exigée |
| `CORE_BANKING_SERVICE_URL`, `PAYMENT_SERVICE_URL`, `NOTIFICATION_SERVICE_URL` | valeurs fictives dans `.env.example` | Routes préexistantes, si ces services sont utilisés |
| `REDIS_HOST`, `REDIS_PORT`, `RATE_LIMIT_*`, `CORS_ALLOWED_ORIGINS` | voir `.env.example` | Limitation de débit et CORS |
| `RESILIENCE_*`, `MAX_BODY_BYTES`, `KYC_MAX_BODY_BYTES`, `LOG_LEVEL`, `LOG_FORMAT` | voir `.env.example` | Résilience, validation et logs |

Docker Compose utilise `host.docker.internal` pour les faux services locaux. Pour Swarm, `docker-stack.yml` fournit par défaut les noms DNS d'overlay ci-dessus. `docker stack deploy` ne charge pas automatiquement `.env` : les variables surchargées doivent être exportées dans le shell PowerShell avant la commande.

Aucun mot de passe ou clé privée n'est à ajouter au dépôt, aux variables YAML ou à l'image. Le stack existant exige le secret Swarm externe `redis_password`; créez-le depuis un fichier protégé selon la politique de l'exploitation. Les mots de passe et clés privées requis par Identity/Coach doivent être fournis séparément par des secrets Swarm selon leurs contrats.

## Démarrage local

Le Compose de ce dépôt lance uniquement Redis et le Gateway. Le Gateway utilise `http://identity-service:8081` et le JWKS correspondant sur le réseau Compose ; il ne peut joindre Identity que si ce service est ajouté au même projet/réseau. Le dépôt Identity, son Compose/Dockerfile et ses paramètres PostgreSQL ne sont pas présents dans cet environnement. Une configuration combinée ne peut donc pas être créée ou validée ici sans inventer des chemins, variables ou images. Le Compose Gateway seul ne constitue pas un parcours de bout en bout Identity.

```powershell
Copy-Item .env.example .env
# Les URLs Identity doivent utiliser le DNS Docker identity-service, jamais localhost depuis le Gateway.
# Adapter les URLs des autres services sans y mettre de secret committable.
docker compose up -d --build
docker compose ps
docker compose config
curl.exe -i http://localhost:8080/healthz
```

Seul le port 8080 du Gateway est publié ; Redis reste interne au réseau. Une fois le Compose Identity/PostgreSQL fourni, il faudra les réunir dans un même projet Compose et vérifier que `identity-service` et le Gateway partagent le même réseau. Aucun parcours Docker vers Identity n'a été exécuté. Arrêt sans suppression des volumes : `docker compose down` (ne pas ajouter `-v`).

## Build et déploiement Swarm

Construisez l'image Gateway. Pour un Swarm multi-nœuds, poussez-la dans un registre accessible par tous les nœuds et utilisez un tag immuable ; les commandes ci-dessous emploient des noms d'exemple fictifs.

```powershell
docker build -t registry.example.invalid/demo/api-gateway:1.0.0 .
docker login registry.example.invalid
docker push registry.example.invalid/demo/api-gateway:1.0.0
```

Sur un manager Swarm, initialisez le cluster uniquement s'il ne l'est pas déjà, puis créez une fois le réseau partagé et le secret Redis externe requis :

```powershell
docker info --format '{{.Swarm.LocalNodeState}}'
docker swarm init
docker network create --driver overlay --opt encrypted --attachable gateway
# Depuis une source protégée, jamais depuis une valeur inscrite dans le dépôt :
Get-Content -Raw 'C:\chemin\protege\redis_password.txt' | docker secret create redis_password -
```

Configurez les valeurs selon les noms d'image/versions réellement approuvés. L'exemple du tag doit exister au registre et l'identité des deux images aval reste à confirmer par leurs équipes.

```powershell
$env:IMAGE_REPO = 'registry.example.invalid/demo/api-gateway'
$env:IMAGE_TAG = '1.0.0'
$env:IDENTITY_SERVICE_URL = 'http://identity-service:8081'
$env:FINANCIAL_COACH_SERVICE_URL = 'http://financial-coach-service:8082'
$env:JWKS_URI = 'http://identity-service:8081/.well-known/jwks.json'
$env:JWT_ISSUER = 'identity-service'
$env:JWT_AUDIENCE = 'financial-coach-service'
docker stack config -c docker-stack.yml
docker stack deploy --with-registry-auth -c docker-stack.yml gateway
docker stack services gateway
docker service ps gateway_api-gateway
```

Le service Gateway sera accessible sur le port 8080 des nœuds. Pour HTTPS, utilisez le fichier `docker-stack.tls.yml` et les secrets TLS décrits dans ce fichier ; ne mettez pas de certificat privé ou de mot de passe dans Git. Après déploiement, vérifiez `docker service logs --tail 100 gateway_api-gateway` et `curl.exe -i http://<adresse-du-noeud>:8080/healthz`. `docker stack rm gateway` arrête cette stack, mais ne supprime pas le réseau partagé ni les services des équipes.

Le stack Gateway contient aussi Redis et le déclare sur le même réseau privé. Il ne déploie pas Identity/Financial Coach car les images, la configuration et les dépendances de ces applications ne sont pas fournies dans ce dépôt. Si un nom DNS, port, audience JWT, chemin Identity ou contrat de rôle diffère des valeurs ci-dessus, confirmez-le avec l'équipe propriétaire et surchargez les variables avant le déploiement.
