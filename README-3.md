# README 3 — Lancer les trois microservices en parallèle

Ce guide décrit le démarrage **sans Docker**, avec une fenêtre PowerShell par service : API Gateway, Identity et
Financial. Vous pourrez ensuite les arrêter et passer à Docker dans un second temps.

Les commandes de démarrage exactes d'Identity et Financial dépendent de leurs projets. Remplacez les chemins et
commandes exemples par ceux indiqués dans le README de chaque service.

## Architecture utilisée

```text
Client / navigateur
        |
        | http://localhost:8080
        v
API Gateway (PowerShell)
        |                         |
        | localhost:8081          | localhost:8082
        v                         v
Identity (PowerShell)       Financial (PowerShell)
```

Dans ce mode, les trois applications tournent directement sur Windows. Le fichier `docker-compose.yml` n'est pas
utilisé. Il servira plus tard pour démarrer le Gateway/Redis en conteneurs, après avoir adapté le Compose pour
Identity et Financial si vous souhaitez également les containeriser.

Dans cette architecture, le client appelle le Gateway, pas les services directement. Le Gateway route les chemins
et retire `/api` avant l'envoi :

| Appel du client au Gateway | Service cible | Chemin reçu par le service |
|---|---|---|
| `/api/auth/...`, `/api/users/...`, `/api/kyc/...` | Identity | chemin sans le préfixe `/api` |
| `/api/accounts/...` | Financial (si c'est le service bancaire) | chemin sans le préfixe `/api` |

Confirmez que Financial gère bien les comptes. S'il s'agit plutôt du service de paiement, le routage existant est
`/api/payments/**` vers `PAYMENT_SERVICE_URL`, et non `/api/accounts/**`.

## Pré-requis

- Java 21 et Maven 3.9 pour ce Gateway. Identity et Financial peuvent avoir des outils de build différents :
  consultez leurs README.
- Les deux services configurés avec leurs dépendances (par exemple bases de données), si nécessaire.
- Identity doit être compatible avec les attentes JWT du Gateway : algorithme **RS256**, issuer
  `identity-service` par défaut, clé publique JWKS à `/.well-known/jwks.json`, et claims `sub` et `role`
  (`USER` ou `ADMIN`). Si vos valeurs diffèrent, changez les variables du Gateway.
- Les ports et routes ci-dessous sont les valeurs par défaut de ce dépôt : adaptez-les aux services réels.

## Démarrage local — les trois services dans trois fenêtres PowerShell

### Étape 1 — Vérifier les ports et contrats

Dans les README d'Identity et Financial, confirmez :

1. La commande de démarrage de chaque service.
2. Le port utilisé (par défaut `8081` pour Identity et `8082` pour Financial).
3. La route de connexion, la méthode HTTP et le JSON attendus par Identity.
4. Une route de compte existante dans Financial. Le Gateway envoie `/api/accounts/...` vers `/accounts/...`.
5. Pour Identity, l'URL exacte du JWKS et la valeur `iss` des tokens émis.

Les ports doivent être disponibles. Valeurs attendues par défaut : Identity `8081`, Financial `8082`, Gateway
`8080`. Le Gateway autorise sans token `POST /api/auth/login`, `POST /api/auth/refresh` et
`POST /api/users/register`. Une autre méthode ou un autre chemin peut être rejeté par sa configuration de sécurité.

### Étape 2 — Fenêtre PowerShell n° 1 : démarrer Identity

Ouvrez une fenêtre PowerShell, allez dans le dossier du projet Identity et lancez la commande de son README.
Exemples pour un projet Spring Boot :

```powershell
Set-Location C:\chemin\vers\identity
# Si le projet contient Maven Wrapper :
.\mvnw.cmd spring-boot:run
# Sinon, utilisez Maven installé :
# mvn spring-boot:run
```

Si Identity utilise Gradle ou un autre framework, utilisez sa commande documentée à la place. Laissez cette
fenêtre ouverte. Vérifiez que le service écoute sur le port attendu et que le JWKS est disponible :

```powershell
curl.exe -i http://localhost:8081/.well-known/jwks.json
```

Cette URL doit correspondre à la configuration JWKS du Gateway. Si Identity n'expose pas ce chemin, configurez
`JWKS_URI` avec son endpoint réel et vérifiez que celui-ci retourne un JWKS exploitable pour RS256.

### Étape 3 — Fenêtre PowerShell n° 2 : démarrer Financial

Ouvrez une deuxième fenêtre PowerShell, allez dans le dossier du projet Financial et lancez sa commande de
démarrage. Exemples pour un projet Spring Boot :

```powershell
Set-Location C:\chemin\vers\financial
.\mvnw.cmd spring-boot:run
# Ou, si le projet n'a pas Maven Wrapper :
# mvn spring-boot:run
```

Si Financial utilise Gradle ou un autre framework, utilisez la commande de son README. Laissez cette fenêtre
ouverte et vérifiez que Financial écoute sur `8082` et que sa route de compte fonctionne. Utilisez un endpoint de
santé s'il existe ; le chemin exact dépend de son projet.

### Étape 4 — Fenêtre PowerShell n° 3 : démarrer le Gateway

Dans la fenêtre du Gateway, vérifiez d'abord que vous êtes à la racine du dépôt, puis vérifiez le Maven Wrapper :

```powershell
Get-Location
Test-Path .\mvnw.cmd
.\mvnw.cmd -version
```

Au premier lancement, le Wrapper télécharge Maven 3.9.9 ; une connexion Internet est donc nécessaire. Java 21
doit être installé. Définissez ensuite les adresses des deux services pour **ce terminal**, puis lancez le Gateway :

```powershell
$env:IDENTITY_SERVICE_URL = "http://localhost:8081"
$env:CORE_BANKING_SERVICE_URL = "http://localhost:8082"
$env:JWKS_URI = "http://localhost:8081/.well-known/jwks.json"
$env:JWT_ISSUER = "identity-service"
.\mvnw.cmd spring-boot:run
```

Si votre service Identity a un autre issuer, une autre URL JWKS ou un autre port, modifiez les valeurs avant de
lancer le Gateway. Ces variables ne sont définies que dans cette fenêtre PowerShell ; vous devez les redéfinir si
vous ouvrez un nouveau terminal.

Le Gateway écoute sur `http://localhost:8080`. Il utilise Redis pour le rate limiting. Sans Redis local sur
`localhost:6379`, le Gateway peut démarrer et continuer à traiter les requêtes en mode **fail-open**, mais le
rate limiting ne sera pas appliqué tant que Redis n'est pas disponible. Pour l'instant, vous pouvez travailler
ainsi ou démarrer Redis localement avec l'outil de votre choix ; le Compose existant démarre Redis, mais cela
utiliserait Docker dès maintenant.

Vérifiez l'état de santé et les journaux :

```powershell
curl.exe -i http://localhost:8080/actuator/health
```

Laissez cette troisième fenêtre ouverte comme les deux autres. Le démarrage du Gateway ne garantit pas que les
services aval sont joignables. Le premier appel protégé peut déclencher le téléchargement du JWKS.

### Étape 5 — Tester le parcours complet

1. **Connexion** : appelez la vraie route de login d'Identity à travers le Gateway, en adaptant la méthode et le
   JSON à son contrat. Dans PowerShell, ne tapez pas les lignes `POST` ou `Content-Type` seules : ce sont des
   éléments de la requête HTTP, pas des commandes PowerShell. Utilisez `curl.exe` :

   ```powershell
   curl.exe -i -X POST "http://localhost:8080/api/auth/login" `
     -H "Content-Type: application/json" `
     -d '{"email":"VOTRE_EMAIL","password":"VOTRE_MOT_DE_PASSE"}'
   ```

   Les propriétés `email` et `password` sont un exemple courant : remplacez-les par les noms exacts attendus par
   Identity. Si le service utilise un autre chemin de login, adaptez `/api/auth/login` en conséquence.

2. **Vérifier le token** : récupérez le JWT retourné et confirmez que son issuer est `identity-service`, qu'il est
   signé avec la clé publiée dans le JWKS et qu'il contient un `sub` et un `role` valide.

3. **Lire un compte** : appelez une route réellement implémentée par Financial en passant par le Gateway :

   ```powershell
   curl.exe -i "http://localhost:8080/api/accounts/42/balance" `
     -H "Authorization: Bearer VOTRE_JWT"
   ```

   Remplacez le chemin par un endpoint réellement existant et `VOTRE_JWT` par la valeur `accessToken` reçue
   d'Identity, sans chevrons. Le service Financial recevra le chemin après retrait de `/api`, par exemple
   `/accounts/42/balance`.

4. **Tester les refus** : répétez la requête sans JWT, avec un JWT invalide, puis avec un utilisateur qui n'a pas
   accès au compte. Aucun cas ne doit divulguer les données d'un autre utilisateur.

Pour les appels depuis un navigateur, ajoutez l'origine réelle du frontend à `CORS_ALLOWED_ORIGINS` dans
l'environnement de la fenêtre PowerShell du Gateway avant de le lancer, par exemple :

```powershell
$env:CORS_ALLOWED_ORIGINS = "http://localhost:3000"
```

Si le Gateway est déjà en marche, arrêtez-le avec `Ctrl+C`, définissez la variable, puis relancez-le.

## Où changer les adresses et ports

Pour le lancement sans Docker, définissez dans la fenêtre PowerShell du Gateway les adresses locales suivantes :

```powershell
$env:IDENTITY_SERVICE_URL = "http://localhost:8081"
$env:CORE_BANKING_SERVICE_URL = "http://localhost:8082"
$env:JWKS_URI = "http://localhost:8081/.well-known/jwks.json"
$env:JWT_ISSUER = "identity-service"
```

Si les ports, issuer ou chemin JWKS d'Identity sont différents, adaptez les valeurs correspondantes. Si Financial
gère les paiements plutôt que les comptes, définissez également :

```powershell
$env:PAYMENT_SERVICE_URL = "http://localhost:8082"
```

et utilisez les routes `/api/payments/**` déjà prévues. Redémarrez le Gateway après toute modification des variables.

## Plus tard — passer les trois services à Docker

N'utilisez pas `localhost` ou `host.docker.internal` comme adresse entre conteneurs. Ajoutez Identity et Financial
au même fichier Compose (ou au même réseau Docker externe) que le Gateway, puis utilisez leurs noms DNS Compose,
par exemple :

```yaml
IDENTITY_SERVICE_URL: http://identity-service:8081
CORE_BANKING_SERVICE_URL: http://financial-service:8082
JWKS_URI: http://identity-service:8081/.well-known/jwks.json
REDIS_HOST: redis
```

Les services doivent écouter sur `0.0.0.0` dans leurs conteneurs et rejoindre le réseau commun. Publiez vers la
machine hôte uniquement le port du Gateway (`8080`), pas les ports internes d'Identity, Financial ou Redis.
Les chemins `build:` doivent pointer vers les dossiers réels contenant les Dockerfiles. Le Compose de ce dépôt
n'inclut pas encore ces deux services : cette variante nécessite donc de le compléter avec leurs définitions et
leurs éventuelles bases de données.

## Dépannage

| Symptôme | Vérifications |
|---|---|
| `.\mvnw.cmd` est introuvable | Vérifier que PowerShell est dans le dossier du Gateway et que `mvnw.cmd` ainsi que `.mvn\wrapper\maven-wrapper.properties` sont présents. |
| `502` / service indisponible | Identity ou Financial est démarré, son port est correct et le Gateway utilise la bonne URL `localhost`. |
| JWT rejeté / `401` | Token présent et non expiré ; signature RS256, `iss`, `JWKS_URI` et clé publique correspondent. |
| `403` sur une route protégée | Claim `role` égal à `USER` ou `ADMIN`; les routes internes de débit/crédit restent interdites aux clients. |
| `404` | Le chemin existe dans le service après retrait du préfixe `/api`; la méthode HTTP est la bonne. |
| JWKS inaccessible | Identity expose bien `/.well-known/jwks.json`; vérifiez l'adresse, le port et les journaux d'Identity. |
| Redis en erreur | Sans Redis local sur `localhost:6379`, le Gateway peut fonctionner en fail-open, mais le rate limiting est désactivé. |
| CORS dans le navigateur | Autoriser l'origine exacte du frontend dans `CORS_ALLOWED_ORIGINS`; éviter `*` avec des credentials. |

Commandes de diagnostic utiles :

```powershell
curl.exe -i http://localhost:8080/actuator/health
curl.exe -i http://localhost:8081/.well-known/jwks.json
```

Les journaux de chaque application s'affichent dans sa propre fenêtre PowerShell.

## Arrêter l'environnement

Dans chacune des trois fenêtres, appuyez sur `Ctrl+C` pour arrêter le service correspondant. Si un service ne
s'arrête pas, utilisez la procédure d'arrêt indiquée dans son propre README.

Pour le détail de l'état attendu et des tâches propres à chaque service, consultez aussi
[`README-2.md`](README-2.md). Pour les commandes et la configuration générale du Gateway, consultez
[`README.md`](README.md).
