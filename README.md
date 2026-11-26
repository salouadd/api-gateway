# API Gateway - Digital Banking Platform

Gateway unique de la plateforme, construit avec Spring Boot 4, Spring Cloud Gateway WebFlux et Java 21. Il écoute sur le port 8080 par défaut. Les appels métier nécessitent un JWT RS256 dont l'issuer et l'audience sont validés avec le JWKS public d'Identity. Le JWT Bearer est transmis sans modification au service aval.

## Routes principales

| Chemin | Service cible | Chemin transmis |
|---|---|---|
| `POST /users/register`, `POST /users/login`, `/users/**`, `/kyc/**` | Identity (`identity-service:8081`) | identique |
| `/.well-known/jwks.json` | Identity | identique, public |
| `/api/v1/coach/**` | Financial Coach (`financial-coach-service:8082`) | identique |
| `/api/users/**`, `/api/auth/**`, `/api/kyc/**` | Identity (compatibilité historique) | `/api` retiré |
| `/api/accounts/**`, `/api/payments/**`, `/api/notifications/**` | services historiques | `/api` retiré |

Le Coach exige `ROLE_USER`; les chemins `/actuator/**` exigent `ROLE_ADMIN`. `/healthz` est réservé aux sondes du conteneur. `sub` est un e-mail; `X-User-Id` est dérivé du claim `userId`, pas du sujet.

## Configuration et lancement

Voir [`.env.example`](.env.example) pour les variables et [README-11.md](README-11.md) pour les prérequis, le démarrage et le déploiement Swarm. Les URLs Identity par défaut dans Compose sont `http://identity-service:8081` et `http://identity-service:8081/.well-known/jwks.json`. Le Compose de ce dépôt ne contient pas Identity/PostgreSQL, absents de l'environnement courant ; l'intégration Docker complète reste bloquée jusqu'à obtention de leur configuration.

```powershell
# Tests et build du Gateway (les tests d'intégration Redis nécessitent Docker)
.\mvnw.cmd verify

# Stack locale
Copy-Item .env.example .env
docker compose up -d --build
curl.exe -i http://localhost:8080/healthz

# Swarm : voir README-11.md pour le registre, le réseau et le secret Redis requis
docker stack deploy --with-registry-auth -c docker-stack.yml gateway
```

Aucun secret, mot de passe ou clé privée ne doit être enregistré dans Git, YAML ou l'image. Le Gateway utilise uniquement le JWKS public d'Identity.
