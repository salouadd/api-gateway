# Guide d'integration des microservices

Ce guide décrit l'état observable du dépôt **API Gateway** et les étapes à réaliser pour intégrer les services
**Identity** et **Financial**. Seul le code du gateway est disponible dans ce dépôt : les éléments attribués à
Identity et Financial ci-dessous sont donc des **objectifs/points à vérifier**, pas une confirmation qu'ils sont
déjà implémentés.

## 1. Vue d'ensemble et hypothèses

L'architecture cible est :

```text
Client / Frontend
       |
       | HTTP : http://localhost:8080
       v
API Gateway :8080
       |----------------------|
       v                      v
Identity :8081          Financial :8082
  utilisateurs, JWT       comptes, soldes, opérations
```

Le client appelle uniquement le gateway. Le gateway route les requêtes vers le bon service et valide les JWT.
Identity et Financial n'ont pas besoin de s'appeler directement pour que cette architecture fonctionne.

**Hypothèses à confirmer avant l'intégration :**

- « Financial » est le service bancaire attendu par le gateway sous le nom de configuration
  `CORE_BANKING_SERVICE_URL`.
- Identity écoute sur `8081`, Financial sur `8082`.
- Financial expose les routes internes `/accounts/**`. Le gateway retire le préfixe `/api` avant l'envoi :
  `GET /api/accounts/123` devient `GET /accounts/123`.
- Les routes exactes, méthodes HTTP et corps JSON doivent être comparés aux contrats réels des deux services.

## 2. État de l'API Gateway

### Déjà présent dans ce dépôt

- Routage vers Identity pour `/api/users/**`, `/api/auth/**` et `/api/kyc/**`.
- Routage vers le service bancaire pour `/api/accounts/**`.
- URL des services externalisées en variables d'environnement :
  `IDENTITY_SERVICE_URL` et `CORE_BANKING_SERVICE_URL`.
- Validation des JWT avec signature **RS256**, clés publiques via JWKS et vérification de l'issuer.
- Rôles `USER` et `ADMIN`, routes publiques prévues pour inscription/connexion/renouvellement,
  limitation de débit, CORS, identifiant de trace, gestion des erreurs et circuit breaker.
- En-têtes `X-User-Id` et `X-User-Role` transmis aux services à partir du JWT validé par le gateway ;
  les valeurs entrantes du client sont retirées.
- Compose local du gateway avec Redis. Dans ce Compose, les URL de services sont actuellement configurées
  en `host.docker.internal`, car elles sont prévues pour des services lancés sur la machine hôte.

### À terminer ou confirmer pour votre intégration

1. Confirmer les noms, ports, chemins HTTP et formats JSON réellement utilisés par Identity et Financial.
2. Remplacer les URL de `docker-compose.yml` si les services tournent comme conteneurs sur le même réseau :
   utiliser leurs noms DNS Docker, par exemple `http://identity-service:8081` et
   `http://financial-service:8082`, et non `localhost`.
3. Vérifier la concordance du JWT (issuer, algorithme, JWKS et claims) entre Identity et le gateway.
4. Ajouter les services Identity et Financial au Compose commun, ou les connecter au même réseau Docker externe.
5. Exécuter les tests d'intégration de bout en bout avec les vraies réponses des services.

## 3. Service Identity

### Ce que le gateway attend déjà

- URL de base configurable via `IDENTITY_SERVICE_URL`.
- Routes entrantes du gateway : `/api/auth/**`, `/api/users/**`, `/api/kyc/**`.
- Les chemins `/api` sont retirés avant le transfert. Par exemple, `/api/auth/login` est envoyé à Identity
  sous `/auth/login`.
- Endpoint JWKS par défaut : `/.well-known/jwks.json`, configurable via `JWKS_URI`.
- Émetteur JWT attendu par défaut : `identity-service`, configurable via `JWT_ISSUER`.
- Les tokens doivent être signés en RS256 et fournir au minimum un `sub` (identifiant utilisateur) et un claim
  `role` égal à `USER` ou `ADMIN`. `iss`, `exp` et, s'il est utilisé, `nbf` doivent être corrects.

### À réaliser/vérifier dans Identity

1. **Démarrage et configuration**
   - Vérifier que le service démarre sur le port `8081` (ou décider d'un autre port et mettre à jour le gateway).
   - Rendre le port configurable par variable d'environnement si possible.
   - Ajouter un endpoint de santé, par exemple `/actuator/health`, si le service utilise Spring Actuator.

2. **Authentification**
   - Implémenter les routes de connexion, inscription et renouvellement prévues par votre contrat.
   - Comparer les routes du service aux routes appelées par le client : le gateway transmet le chemin après avoir retiré `/api`.
   - Définir précisément le JSON de requête/réponse et tester le chemin complet à travers le gateway.

3. **Émission des JWT**
   - Émettre des tokens RS256 avec `iss=identity-service` (ou configurer `JWT_ISSUER` autrement).
   - Inclure un `sub` stable et un claim `role` avec les valeurs `USER` ou `ADMIN`.
   - Définir et vérifier les durées de validité (`exp`) et éventuellement la date de début (`nbf`).
   - Protéger la clé privée comme un secret ; ne jamais la committer ni l'inclure dans l'image.

4. **Publication de la clé publique**
   - Exposer `GET /.well-known/jwks.json` depuis Identity.
   - Vérifier que le JWKS contient la clé publique correspondant à la clé privée utilisée pour signer les tokens,
     avec un `kid` stable et les informations nécessaires à RS256.
   - Tester que le gateway peut accéder à cette URL depuis son conteneur.

5. **Tests Identity**
   - Tester un login valide et invalide, l'inscription, le renouvellement et l'expiration du token.
   - Vérifier qu'un JWT émis est accepté par le gateway et qu'un token avec mauvais issuer, signature, expiration
     ou rôle est rejeté.

## 4. Service Financial

### Ce que le gateway attend déjà

- URL de base configurable via `CORE_BANKING_SERVICE_URL`.
- Route entrante `/api/accounts/**`, envoyée à Financial sous `/accounts/**`.
- Les requêtes protégées arrivent avec le JWT `Authorization` et, si disponibles, `X-User-Id` et `X-User-Role`
  reconstruits par le gateway à partir du token validé.
- Le gateway interdit directement les routes `/api/accounts/*/debit/**` et
  `/api/accounts/*/credit/**` aux clients. Elles doivent rester des opérations internes, pas des API publiques.

### À réaliser/vérifier dans Financial

1. **Démarrage et configuration**
   - Vérifier que le service écoute sur `8082`, ou configurer `CORE_BANKING_SERVICE_URL` avec le bon port.
   - Ajouter Financial au même réseau que le gateway.
   - Ne pas publier son port directement sur Internet ; seul le gateway doit être accessible au client.

2. **Contrat HTTP**
   - Définir les routes de lecture et d'écriture des comptes, leurs méthodes, paramètres et JSON.
   - Vérifier que chaque chemin attendu par le frontend correspond à `/api/accounts/**` côté gateway et au chemin
     Financial obtenu après retrait de `/api`.
   - Documenter les statuts d'erreur cohérents (par exemple compte absent, accès interdit, fonds insuffisants).
   - Si le dashboard du gateway est utilisé, vérifier spécifiquement les routes
     `/accounts/{accountId}/balance` et `/accounts/{accountId}/transactions?limit=5`.

3. **Droits d'accès et identité**
   - Financial doit vérifier qu'un utilisateur ne peut consulter ou modifier que les comptes qui lui appartiennent.
   - Ne faites jamais confiance à `X-User-Id` ou `X-User-Role` si Financial peut être appelé directement par un client.
     Dans un réseau privé limité au gateway, ces en-têtes peuvent être consommés comme identité propagée ; pour une
     défense plus forte, Financial valide également le JWT (signature/JWKS/issuer) ou utilise une authentification
     de service à service.
   - Vérifier que les routes de débit/crédit ne sont accessibles qu'au service autorisé à les appeler et ne sont
     pas exposées par une route publique du gateway.

4. **Règles métier et données**
   - Implémenter et tester les règles métier de compte, solde, historique et autorisation.
   - Configurer la base de données de Financial séparément ; le gateway ne partage pas la base de données métier.
   - Prévoir migrations et données de test sans utiliser de données sensibles réelles.

5. **Tests Financial**
   - Tester les cas autorisés et refusés, les comptes inexistants, les erreurs métier et les appels répétés.
   - Tester les endpoints directement dans le réseau de développement, puis à travers le gateway.

## 5. Étapes d'intégration dans Docker Compose

### Étape 1 — Réunir les projets

Décider d'un dossier commun et vérifier que chaque service possède un Dockerfile fonctionnel. Exemple :

```text
projet/
  api-gateway/
  identity/
  financial/
```

Les chemins de build ci-dessous sont des exemples à adapter à la structure réelle des dépôts.

### Étape 2 — Partager le réseau Docker

Le gateway doit pouvoir résoudre Identity et Financial par leur nom de service. Si vous avez un Compose commun,
déclarez tous les services sur le même réseau. Pour des dépôts séparés, créez un réseau externe partagé et
déclarez-le comme `external: true` dans chaque Compose.

### Étape 3 — Configurer les URL du gateway

Dans le service `api-gateway` du Compose commun, réglez au minimum :

```yaml
environment:
  IDENTITY_SERVICE_URL: http://identity-service:8081
  CORE_BANKING_SERVICE_URL: http://financial-service:8082
  JWKS_URI: http://identity-service:8081/.well-known/jwks.json
  JWT_ISSUER: identity-service
  REDIS_HOST: redis
  REDIS_PORT: "6379"
```

Les noms `identity-service` et `financial-service` doivent correspondre aux clés `services:` du Compose.
Conservez également les autres variables et paramètres nécessaires du gateway (CORS, rate limiting, TLS, etc.).
Ne mettez aucune clé privée ni aucun mot de passe directement dans un fichier versionné.

### Étape 4 — Définir la publication des ports

- Publier le port du gateway, par exemple `8080:8080`, pour le frontend.
- Garder les ports d'Identity et Financial accessibles uniquement depuis le réseau Docker.
- Garder Redis interne au réseau ; il n'a pas besoin d'être exposé publiquement.

### Étape 5 — Démarrer et diagnostiquer

Depuis le dossier qui contient le fichier Compose commun :

```powershell
docker compose config
docker compose up -d --build
docker compose ps
docker compose logs -f api-gateway
```

`docker compose config` doit réussir avant le démarrage. Ensuite, vérifier les journaux de chaque service en cas
d'erreur. Un conteneur qui écoute sur `localhost` à l'intérieur de son propre conteneur ne sera pas joignable par
les autres : l'application doit écouter sur `0.0.0.0` dans le conteneur.

## 6. Recette de validation, dans l'ordre

1. **Santé du gateway**

   ```powershell
   curl.exe -i http://localhost:8080/actuator/health
   ```

2. **JWKS depuis le poste de développement**

   ```powershell
   curl.exe -i http://localhost:8081/.well-known/jwks.json
   ```

   Ce contrôle vérifie l'endpoint côté hôte. Il faut également s'assurer que le gateway le résout avec le nom DNS
   Docker défini par `JWKS_URI`.

3. **Authentification par le gateway**

   Appeler la route de login réellement définie par Identity à travers `http://localhost:8080/api/...`, avec la
   méthode et le JSON attendus par son contrat. Vérifier que la réponse contient un JWT et que ses claims
   `iss`, `sub`, `role` et `exp` sont corrects.

4. **Route protégée de Financial**

   Appeler une route existante sous `/api/accounts/...` avec l'en-tête
   `Authorization: Bearer <JWT>`. Vérifier à la fois la réponse et les journaux de Financial.

5. **Contrôles négatifs**

   Répéter l'appel sans token, avec un token invalide, puis avec un utilisateur qui ne possède pas le compte.
   Vérifier qu'aucune donnée de compte non autorisée n'est renvoyée.

6. **Résilience**

   Arrêter Financial temporairement et vérifier que le gateway renvoie son erreur de repli au lieu de rester bloqué.
   Redémarrer le service et vérifier que les requêtes réussissent de nouveau.

## 7. Points encore ouverts

- Les dépôts et le code d'Identity et Financial n'ont pas été examinés dans le cadre de ce guide : leurs routes,
  sécurité, base de données, Dockerfiles et tests restent à confirmer.
- Le nom « Financial » est traité ici comme le service Core Banking. Si ce service réalise des paiements plutôt que
  la gestion de comptes, il faut le configurer comme Payment (`PAYMENT_SERVICE_URL`) et ajouter/vérifier les routes
  `/api/payments/**` ; les routes actuelles `/api/accounts/**` continuent de viser Core Banking.
- Le dashboard du gateway appelle aussi un service de notifications. Comme celui-ci ne fait pas partie des trois
  services cités, toutes les parties du dashboard ne seront disponibles que si Notification est également ajouté
  ou si l'agrégation est adaptée.
- Les noms de chemins, ports, secrets et JSON utilisés en production doivent être établis dans un contrat d'API
  partagé et testés avant le déploiement.

## 8. Commandes du dépôt Gateway

À exécuter depuis la racine du dépôt du gateway :

```powershell
.\mvnw.cmd verify
docker compose up -d --build
docker compose ps
docker compose logs -f api-gateway
```

Le README principal contient les informations générales du gateway et les variables d'environnement :
voir [`README.md`](README.md).
