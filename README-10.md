# README 10 - Faire fonctionner Gateway, Identity et Financial avec Docker

Ce guide explique comment démarrer les trois applications dans Docker, sur un réseau unique
`banking-network`.

## 1. Architecture Docker

```text
Navigateur / client
        |
        | http://localhost:8080
        v
api-gateway :8080
        |
        +--> identity-service:8081
        |
        +--> financial-service:8082
        |
        +--> redis:6379
```

Les appels entrants passent uniquement par le Gateway. Les trois services doivent être placés dans
le même réseau Docker Compose.

À l'intérieur de Docker :

- utiliser `http://identity-service:8081`, pas `localhost:8081`
- utiliser `http://financial-service:8082`, pas `localhost:8082`
- utiliser `redis` comme hôte Redis, pas `localhost`
- publier uniquement le port `8080` du Gateway vers l'hôte

## 2. Prérequis

- Docker Desktop démarré
- Java 21 seulement si vous devez compiler les services hors Docker
- Docker Compose
- Les Dockerfiles ou instructions de démarrage de Identity et Financial
- Les ports hôte `8080`, `8081` et `8082` disponibles

Vérifier Docker :

```powershell
docker version
docker compose version
```

## 3. Organisation recommandée des dossiers

Le fichier Compose commun peut se trouver dans le dossier Gateway :

```text
workspace\
  api-gateway-main\
    docker-compose.yml
    Dockerfile
  identity\
    Dockerfile
  financial\
    Dockerfile
```

Dans cet exemple, les chemins build sont `../identity` et `../financial`.

## 4. Compose complet

Remplacer les blocs `build` ci-dessous si les Dockerfiles des autres équipes sont placés ailleurs.
Ce modèle doit être enregistré dans le fichier `docker-compose.yml` du dossier Gateway.

```yaml
services:
  redis:
    image: redis:7-alpine
    healthcheck:
      test: ["CMD", "redis-cli", "ping"]
      interval: 5s
      timeout: 3s
      retries: 5
    networks:
      - banking-network
    restart: unless-stopped

  identity-service:
    build:
      context: ../identity
      dockerfile: Dockerfile
    expose:
      - "8081"
    environment:
      SERVER_PORT: "8081"
    networks:
      - banking-network
    restart: unless-stopped

  financial-service:
    build:
      context: ../financial
      dockerfile: Dockerfile
    expose:
      - "8082"
    environment:
      SERVER_PORT: "8082"
    networks:
      - banking-network
    restart: unless-stopped

  api-gateway:
    build:
      context: .
      dockerfile: Dockerfile
    depends_on:
      redis:
        condition: service_healthy
      identity-service:
        condition: service_started
      financial-service:
        condition: service_started
    ports:
      - "8080:8080"
    environment:
      SERVER_PORT: "8080"

      IDENTITY_SERVICE_URL: "http://identity-service:8081"
      CORE_BANKING_SERVICE_URL: "http://financial-service:8082"
      JWKS_URI: "http://identity-service:8081/.well-known/jwks.json"
      JWT_ISSUER: "identity-service"

      REDIS_HOST: "redis"
      REDIS_PORT: "6379"
      RATE_LIMIT_ENABLED: "true"
      CORS_ALLOWED_ORIGINS: "http://localhost:3000,http://localhost:5173"
      LOG_LEVEL: "INFO"
      LOG_FORMAT: "ecs"
      RESILIENCE_TIMEOUT_MS: "3000"
    networks:
      - banking-network
    restart: unless-stopped

networks:
  banking-network:
    name: banking-network
    driver: bridge
```

Ne publier ni `8081`, ni `8082`, ni `6379` vers l'hôte sauf si un besoin de développement le
justifie explicitement.

## 5. Adapter les deux autres services

Dans Identity :

- le conteneur écoute sur `0.0.0.0:8081`
- `POST /auth/login` existe à l'intérieur du conteneur
- `GET /.well-known/jwks.json` existe
- les JWT sont signés avec RS256
- les claims `sub`, `role` et `iss` sont présents
- `iss` vaut `identity-service`, sauf si `JWT_ISSUER` est changé dans Gateway

Dans Financial :

- le conteneur écoute sur `0.0.0.0:8082`
- les routes de comptes commencent par `/accounts/**`
- les erreurs métier doivent rester sous forme JSON

Si les noms de services ou ports sont différents, mettre à jour les trois valeurs Gateway :

```yaml
IDENTITY_SERVICE_URL: "http://identity-service:8081"
CORE_BANKING_SERVICE_URL: "http://financial-service:8082"
JWKS_URI: "http://identity-service:8081/.well-known/jwks.json"
```

Ne pas utiliser `localhost` pour ces valeurs lorsque les trois applications tournent dans Docker.

## 6. Démarrer la stack

Depuis le dossier contenant le Compose commun :

```powershell
docker compose config
docker compose up -d --build
docker compose ps
```

Une erreur de validation peut venir d'un chemin `build` invalide ou d'une option Compose inconnue.
Corriger le fichier et relancer `docker compose config`.

Attendre que les services soient démarrés :

```powershell
docker compose logs --tail=100 identity-service
docker compose logs --tail=100 financial-service
docker compose logs --tail=100 api-gateway
docker compose logs --tail=100 redis
```

## 7. Vérifier la résolution réseau

Depuis un conteneur temporaire situé sur le même réseau :

```powershell
docker run --rm --network banking-network curlimages/curl `
  http://identity-service:8081/.well-known/jwks.json

docker run --rm --network banking-network curlimages/curl `
  http://financial-service:8082/accounts/42/balance
```

La première commande doit retourner un JWKS JSON. La seconde doit appeler une route réellement
implémentée par Financial.

## 8. Vérifier depuis l'hôte

```powershell
curl.exe -i http://localhost:8080/actuator/health
curl.exe -i http://localhost:8080/actuator/health/liveness
curl.exe -i http://localhost:8080/actuator/health/readiness
```

Le Gateway doit répondre avant les tests fonctionnels.

## 9. Tester Identity à travers Gateway

Adapter la méthode, le chemin et le JSON au contrat réel d'Identity :

```powershell
curl.exe -i -X POST "http://localhost:8080/api/auth/login" `
  -H "Content-Type: application/json" `
  -d '{"email":"USER@EXAMPLE.COM","password":"PASSWORD"}'
```

Le Gateway transforme `/api/auth/login` en `/auth/login` avant l'appel à Identity.

Si Identity répond correctement, récupérer `accessToken` et l'utiliser pour une route protégée :

```powershell
$token = "COLLER_ICI_ACCESS_TOKEN"

curl.exe -i "http://localhost:8080/api/accounts/42/balance" `
  -H "Authorization: Bearer $token"
```

Le chemin envoyé à Financial est `/accounts/42/balance`.

## 10. Option rapide avec les mocks du dépôt

Si Identity et Financial ne sont pas encore disponibles, le dépôt contient
`tools/MockServices.java`. Il démarre des faux services sur les ports `8081` à `8084` de
la machine hôte.

Démarrer les mocks :

```powershell
Set-Location C:\chemin\vers\api-gateway-main
java tools/MockServices.java
```

Démarrer le Gateway et Redis avec Docker :

```powershell
docker compose up -d --build
```

Le Compose du dépôt utilise actuellement `host.docker.internal` pour joindre les mocks sur
Docker Desktop. Ce mode est destiné aux tests locaux, pas à l'intégration finale.

Tester le JWKS :

```powershell
curl.exe -i http://localhost:8081/.well-known/jwks.json
```

Cette route appartient directement au mock Identity sur l'hôte.
Pour produire un JWT de test, appeler directement le mock :

```powershell
curl.exe -i "http://localhost:8081/auth/login?role=USER&ttl=900"
```

Puis vérifier une route qui utilise les mocks :

```powershell
curl.exe -i "http://localhost:8080/api/accounts/42/balance"
```

## 11. Compose séparé avec réseau externe

Si chaque équipe possède son propre fichier Compose, démarrer d'abord le réseau :

```powershell
docker network create banking-network
```

Dans chaque fichier Compose, déclarer :

```yaml
networks:
  banking-network:
    external: true
```

Puis rattacher chaque service à ce réseau :

```yaml
services:
  identity-service:
    networks:
      - banking-network

networks:
  banking-network:
    external: true
```

Cette solution convient à des dépôts séparés, mais le Compose unique est plus simple pour démarrer
et vérifier l'ensemble.

## 12. Arrêt et remise à zéro

Arrêter la stack :

```powershell
docker compose down
```

Arrêter et supprimer les volumes locaux :

```powershell
docker compose down -v
```

Reconstruction complète :

```powershell
docker compose down
docker compose build --no-cache
docker compose up -d
```

Ne pas supprimer automatiquement les volumes de données production avec `down -v`.

## 13. Dépannage

| Symptôme | Vérification |
|---|---|
| `502 Bad Gateway` | Vérifier que le service aval est démarré et joignable sur le réseau |
| `Identity no JWKS` | Vérifier `JWKS_URI` et `/.well-known/jwks.json` |
| `401 Unauthorized` | Vérifier RS256, `iss`, `sub`, `role`, expiration et clé JWKS |
| `403 Forbidden` | Vérifier que `role` vaut `USER` ou `ADMIN` |
| `404 Not Found` | Vérifier que le chemin existe après suppression de `/api` |
| Gateway instable | Lire `docker compose logs api-gateway redis` |
| Hôte invalide | Remplacer `localhost` entre conteneurs par le nom du service |
| Port déjà utilisé | Vérifier avec `netstat -ano` puis arrêter le processus ou changer le port hôte |

Commandes utiles :

```powershell
docker compose ps
docker compose logs --tail=200 api-gateway
docker compose logs --tail=200 identity-service
docker compose logs --tail=200 financial-service
docker compose exec api-gateway curl -fsS http://127.0.0.1:8080/actuator/health
docker compose exec redis redis-cli ping
```
