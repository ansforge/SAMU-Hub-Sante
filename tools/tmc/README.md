# Hub Santé load testing

## Description

Outil de tests de montée en charge pour la plateforme Hub Santé. Les simulations sont construites avec [Gatling](https://gatling.io/) et publient des messages via AMQP (RabbitMQ) grâce au plugin [gatling-amqp](https://github.com/galax-io/gatling-amqp-plugin).

## Circulations

Une seule simulation Gatling, [`TmcSimulation`](src/gatling/java/loadtesting/simulations/TmcSimulation.java), injecte en parallèle les flux de toutes les circulations sélectionnées. Une circulation est un sens d'échange entre deux types d'acteurs, déclaré dans `LoadPlan.CIRCULATIONS` avec son vhost (celui du sender) et ses pools de clients. Les messages envoyés et leurs débits viennent du [profil de charge](#profil-de-charge).

| Clé | Vhost | Sender → recipient |
|---|---|---|
| `15-15-direct-v3` | `15-15_v2.1` | SAMU v3 → SAMU v3 |
| `15-15-direct-v1` | `15-15_v1.5` | SAMU v1 → SAMU v1 |
| `15-15-conversion-v1-v3` | `15-15_v1.5` | SAMU v1 → SAMU v3 |
| `15-15-conversion-v3-v1` | `15-15_v2.1` | SAMU v3 → SAMU v1 |
| `15-18-direct` | `15-nexsis_v1.9` | SAMU CISU direct → NexSIS |
| `18-15-direct` | `15-nexsis_vactive` | NexSIS → SAMU CISU direct |
| `15-18-transcode` | `15-15_v2.1` | SAMU CISU transcodé → NexSIS |
| `18-15-transcode` | `15-nexsis_vactive` | NexSIS → SAMU CISU transcodé |
| `15-smur` | `15-smur_v1.7` | SAMU → SMUR |
| `smur-15` | `15-smur_v1.7` | SMUR → SAMU |
| `15-cap-v3` / `cap-15-v3` | `15-15_v2.1` | SAMU v3 ↔ SI-CAP |
| `15-cap-v1` | `15-15_v1.5` | SAMU v1 → SI-CAP |
| `cap-15-v1` | `15-15_v2.1` | SI-CAP → SAMU v1 |
| `portail-15-v3` / `portail-15-v1` | `15-15_v2.1` | Portail → SAMU v3 / v1 |
| `15-cnr114-v3` / `cnr114-15-v3` | `15-15_v2.1` | SAMU v3 ↔ CNR-114 |
| `sas-15-v3` | `15-sas_v1.0` | SAS → SAMU |

Les messages des circulations `18-15-direct` et `18-15-transcode` sont envoyés en XML (`application/xml`), ceux des autres circulations en JSON (`application/json`). Le format est déclaré dans `LoadPlan.CIRCULATIONS`. Les samples restent tous en JSON : la conversion en XML est faite à la génération du message.

Les circulations transcodées (`15-18-transcode`, `18-15-transcode`) sont les seules où le Dispatcher persiste dans MongoDB : RS-RI et RS-SR côté 15-15, RC-RI côté NexSIS. Les autres messages, RC-EDA transcodé compris, transitent sans persistance. Pour exercer la lecture en base, on y injecte des séquences sur un même dossier (ex. 1 RS-RI puis 4 RS-SR, ou 3 RC-RI distincts).

## Profil de charge

Le profil de charge (`config/load-profile.yaml`, non versionné) décrit, pour chaque circulation, une liste de flux. Un flux est une séquence ordonnée de samples, lancée `rate` fois par seconde :

```yaml
circulations:
  15-15-direct-v3:
    - rate: 42
      messages: [rs-eda-maj.json]
    - rate: 5
      messages: [rs-eda.json]
  18-15-transcode:
    - rate: 5.67
      messages: [rc-ri-creation.json, rc-ri-maj-1.json, rc-ri-maj-2.json]
```

Règles :
- `rate` est le nombre de lancements par seconde du flux (utilisateurs virtuels Gatling), injecté tel quel. Le débit d'un message vaut `rate` × son nombre d'occurrences dans la séquence : pour 17 RC-RI/s en séquences de 3, écrire `rate: 5.67`. Un débit fractionnaire est accepté, `0` désactive le flux.
- `messages` liste des noms de fichiers de [`src/gatling/resources/messages/`](src/gatling/resources/messages/). Ajouter un sample impose de reconstruire l'image.
- Un flux d'un seul message garde le `caseId` du sample. Une séquence de plusieurs messages reçoit un `caseId` neuf (`<senderId>_<UUID>`), partagé par tous ses messages, et une même paire sender/recipient. Les messages d'une séquence sont séparés par `SCENARIO_PAUSE_SECONDS`.
- Dans le rapport Gatling, chaque requête est nommée `<circulation> / <sample>`.
- Une circulation du profil inconnue du code est ignorée.

Le run s'arrête avant l'injection si le profil est absent ou invalide (circulation sans flux, `rate` absent, négatif ou non numérique, `messages` absent ou vide, propriété inconnue, clé dupliquée), si une circulation sélectionnée en est absente, ou si un sample référencé n'existe pas ou ne peut pas être converti au format de la circulation.

> ⚠️ **Transitoire des séquences** : une séquence de k messages n'atteint son débit cible qu'après (k − 1) × `SCENARIO_PAUSE_SECONDS`. Choisir `SCENARIO_DURATION` très supérieur à cette durée pour que le débit moyen du rapport corresponde au profil.

## Variables d'environnement

| Variable | Description |
|---|---|
| `KEY_PASSPHRASE` | Passphrase du certificat client mTLS |
| `CERTIFICATE_PATH` | Chemin absolu vers le certificat client mTLS (PKCS12) |
| `TRUST_STORE_PASSWORD` | Mot de passe du truststore JKS |
| `TRUST_STORE_PATH` | Chemin absolu vers le truststore JKS |
| `RABBITMQ_HOST` | Nom d'hôte RabbitMQ |
| `RABBITMQ_PORT` | Port AMQP RabbitMQ (généralement `5671` pour TLS) |
| `SCENARIO_DURATION` | Durée d'injection des flux en secondes (défaut : `10`) |
| `SCENARIO_PAUSE_SECONDS` | Pause entre deux messages d'une même séquence, en secondes (défaut : `5`) |
| `TMC_SCENARIOS` | Clés des circulations à lancer, séparées par des virgules (ex. `15-15-direct-v3,18-15-transcode`). Défaut : toutes |
| `CLIENTS_CONFIGURATION_FILE` | Chemin du fichier de configuration client (voir [Configuration client](#configuration-client)). Défaut : `config/clients.yaml` |
| `LOAD_PROFILE_FILE` | Chemin du profil de charge (voir [Profil de charge](#profil-de-charge)). Défaut : `config/load-profile.yaml` |

## Configuration client

L'application TMC charge au démarrage la configuration client du Hub. Seuls `client_id` et `perimeters` (`name`, `versions`) sont lus, les autres champs sont ignorés. Le run échoue si le fichier est absent ou invalide : `client_id` manquant ou dupliqué, client sans périmètre, périmètre sans nom ou sans version.

En local `config/clients.yaml` est utilisé par défaut (non versionné). Le chemin d'accès est configurable via la variable `CLIENTS_CONFIGURATION_FILE`.

### Sélection des clients

Pour chaque utilisateur virtuel, chaque flux tire au hasard une paire sender/recipient (deux clients différents) parmi les clients de la configuration qui respectent les contraintes de sa circulation. Tous les messages d'une séquence utilisent la même paire. La routing key utilisée est le clientId du sender sélectionné, sauf pour `18-15-direct` et `18-15-transcode` où elle est fixée à `fr.fire.sga`.

Règles générales :
- Seuls les clients préfixés `fr.health.test.` sont éligibles.
- Les partenaires ont un clientId fixe, qu'ils soient présents ou non dans la configuration : NexSIS `fr.fire.nexsis.sdisZ`, SI-CAP `fr.health.test.si-cap`, Portail `fr.health.test.si-samu`, CNR-114 `fr.health.test.cnr114`, SAS `fr.health.test.ptfsas`.

| Pool | Clients éligibles |
|---|---|
| SAMU v3 | `15-15_v2.1` |
| SAMU v1 | `15-15_v1.5` |
| SAMU CISU direct | `15-nexsis_v1.9` |
| SAMU CISU transcodé | `15-15_v2.1` sans `15-nexsis_v1.9` |
| SAMU (`15-smur`, `smur-15`) | `15-15_v2.1` et `15-smur_v1.7` |
| SMUR | `15-smur_v1.7` sans `15-15_v1.5` ni `15-15_v2.1` |
| SAMU (`sas-15-v3`) | `15-15_v2.1` et `15-sas_v1.0` |

Les contraintes suivantes sont vérifiées au démarrage, pour les seules circulations sélectionnées :
- aucune paire possible : le run échoue avant l'injection, avec un message qui indique la circulation et les clients candidats de chaque côté ;
- une seule paire possible : un log WARN invite à ajouter des clients dans la configuration pour varier les échanges.

## Utilisation en local

### Prérequis

- Java 21
- Droits de connexion :
  - Disposer du certificat client associé à l'utilisateur des tmc
  - Générer un trustStore avec la root CA IGC Santé (TEST/PROD en fonction de l'environnement visé)

### Environnement

Dans `tools/tmc`, dupliquer le fichier `.env.template` en `.env` :

```bash
cp .env.template .env
```

Remplir le fichier `.env` avec :
- les paths **absolus** du certificat et du truststore (`CERTIFICATE_PATH`, `TRUST_STORE_PATH`)
- les mots de passe associés (`KEY_PASSPHRASE`, `TRUST_STORE_PASSWORD`)
- le host et port RabbitMQ (`RABBITMQ_HOST`, `RABBITMQ_PORT`)
- la durée d'injection en secondes (`SCENARIO_DURATION`) et la pause entre les messages d'une séquence (`SCENARIO_PAUSE_SECONDS`)
- le chemin vers le profil de charge (`LOAD_PROFILE_FILE`, `config/load-profile.yaml` par défaut)
- le chemin vers la configuration client (`CLIENTS_CONFIGURATION_FILE`, `config/clients.yaml` par défaut), remplir avec le listing des clients présents dans la topology.

Note : l'exposition des variables via `.env` est gérée par la librairie [dotenv-java](https://github.com/cdimascio/dotenv-java).

### Lancement des tests

Lancer toutes les circulations en parallèle :

```bash
./gradlew runGatlingSimulations
```

Lancer une circulation ou un sous-ensemble (clés, séparées par des virgules) :

```bash
./gradlew runGatlingSimulations -Pscenarios=15-15-direct-v3
./gradlew runGatlingSimulations -Pscenarios=15-15-direct-v3,18-15-transcode
```

Le rapport est écrit dans `build/reports/gatling/tmcsimulation-<timestamp>/`.

#### Mode de charge

Par défaut, chaque flux est injecté à débit constant (`rate` du profil) pendant `SCENARIO_DURATION`. Le mode incrémental part du `rate` du profil et le multiplie par `factor` toutes les `step` secondes, par paliers, jusqu'à la fin de `SCENARIO_DURATION` (le dernier palier est raccourci au reste de la durée) :

```bash
./gradlew runGatlingSimulations -PloadMode=incremental
./gradlew runGatlingSimulations -PloadMode=incremental -PloadStep=60 -PloadFactor=1.05
```

| Argument | Description |
|---|---|
| `-PloadMode` | `constant` (défaut) ou `incremental`, casse ignorée |
| `-PloadStep` | Durée d'un palier en secondes, entier > 0 (défaut : `120`). Ignoré en mode constant |
| `-PloadFactor` | Multiplicateur appliqué à chaque palier, nombre > 1 (défaut : `1.01`). Ignoré en mode constant |

Exemple : `rate: 10`, `SCENARIO_DURATION=300`, `-PloadStep=120 -PloadFactor=2` donne 10 users/s pendant 120 s, 20 pendant 120 s, puis 40 pendant 60 s. Le même mode s'applique à tous les flux sélectionnés. Un `step` supérieur ou égal à `SCENARIO_DURATION` donne un seul palier.

Le run s'arrête avant l'injection si le mode est inconnu ou si, en mode incrémental, `step` ou `factor` est invalide. L'assertion « aucune requête KO » est conservée : le palier où apparaissent les premiers KO se lit dans le rapport.

Ces arguments sont transmis à la JVM Gatling comme propriétés système `tmc.load.mode`, `tmc.load.step` et `tmc.load.factor`. Avec l'image Docker, qui n'utilise pas Gradle, les passer via `JAVA_TOOL_OPTIONS`, par exemple `JAVA_TOOL_OPTIONS="-Dtmc.load.mode=incremental -Dtmc.load.factor=1.05"`.

> ⚠️ Le transitoire des séquences (voir [Profil de charge](#profil-de-charge)) se répète à chaque palier : choisir `step` très supérieur à (k − 1) × `SCENARIO_PAUSE_SECONDS`.

### Tests unitaires

Le code des simulations est testé dans le source set dédié `src/gatlingTest/` (le source set `gatling` dépend déjà de `test`, ce qui interdit l'inverse) :

```bash
./gradlew test
```

> ⚠️ **Point de vigilance Gradle 9** : les tâches `gatlingRun` et `gatlingRecorder` du plugin `io.gatling.gradle` (3.13.5) sont cassées sous Gradle 9 (`gatlingRun` appelle `Project#javaexec`, `gatlingRecorder` lit la propriété `reportsDir` de l'ancienne Convention API, tous deux supprimés en 9.0). Le plugin ne peut pas être mis à jour car gatling-amqp impose Gatling 3.13.5 : utiliser `runGatlingSimulations`, y compris pour une seule circulation. Toute commande qui force l'évaluation de toutes les tâches (ex. `./gradlew tasks`) échoue également.

`runGatlingSimulations` (comme l'image Docker) exécute une seule simulation, `loadtesting.simulations.TmcSimulation`, avec un protocole AMQP par vhost. Le run échoue si une requête est KO (assertion Gatling), si une clé de `TMC_SCENARIOS` est inconnue, si la configuration client ou le profil de charge est absent ou invalide, si une circulation sélectionnée manque au profil, si un sample référencé n'existe pas ou n'est pas convertible, si une circulation sélectionnée n'a aucune paire sender/recipient possible (voir [Sélection des clients](#sélection-des-clients)), ou s'il ne reste aucun flux à injecter (tous à `0`).

## Architecture technique

Sur Confluence sont disponibles [l'expression de besoin](https://ans-esante.atlassian.net/wiki/spaces/HUB/pages/1256292572/Expression+de+besoin) et la [stratégie technique](https://ans-esante.atlassian.net/wiki/spaces/HUB/pages/1257865233/Strat+gie+Technique) retenue pour l'implémentation des tests de montée en charge sur le Hub Santé.

Le document de stratégie technique contient notamment un ADR sur le choix de Gatling par rapport aux autres offres disponibles sur le marché.

Note : la version de Gatling utilisée ici est la `3.13.5`. Il s'agit de la version requise par le plugin [gatling-amqp](https://github.com/galax-io/gatling-amqp-plugin) en version `1.2.10`.

Le moteur TLS natif de Gatling (BoringSSL) est désactivé dans `src/gatling/resources/gatling.conf` : la librairie native est compilée pour glibc et ne peut pas être chargée sur l'image Alpine (musl), ce qui fait échouer Gatling au démarrage. Les connexions AMQP utilisent le TLS de la JDK (`TLSConf`) et ne sont pas impactées.
