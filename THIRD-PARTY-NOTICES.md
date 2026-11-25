# Composants tiers

L'application est publiée sous licence [GNU AGPL version 3](LICENSE). Elle utilise les composants ci-dessous, chacun
sous sa propre licence. Les versions sont celles de `backend/pom.xml`, `frontend/pnpm-lock.yaml` et
`android/app/build.gradle.kts` ; les licences ont été relevées dans les paquets eux-mêmes (fichiers `.pom` et
`package.json`). Liste complète, dépendances indirectes comprises : `mvn -f backend/pom.xml dependency:tree` et
`pnpm --dir frontend licenses list --prod` ; le texte de chaque licence figure dans chaque paquet.

## Serveur (bibliothèques livrées dans le jar)

| Composant | Version | Licence | Avec l'AGPL-3.0 |
|---|---|---|---|
| Spring Boot, Spring Framework, Spring Security, Spring Data JPA | 3.5.16, 6.2.19, 6.5.11, 3.5.13 | Apache-2.0 | compatible |
| Tomcat embarqué | 10.1.55 | Apache-2.0 | compatible |
| Jackson, Micrometer, HikariCP, SnakeYAML, Byte Buddy, Netty (avec BoringSSL), Reactor, Nimbus JOSE + JWT et OAuth 2.0 SDK, Log4j API, Apache Commons, XMLBeans | 2.21.4, 1.15.12, 6.3.3, 2.4, 1.17.8, 4.1.135 et 4.2.19, 3.7.19, 9.37.4 et 9.43.6, 2.24.3, divers, 5.3.0 | Apache-2.0 | compatible |
| Hibernate ORM | 6.6.53.Final | LGPL-2.1-or-later | compatible (bibliothèque non modifiée) |
| Flyway (édition communautaire : `flyway-core`, `flyway-database-postgresql`) | 11.7.2 | Apache-2.0 | compatible |
| Pilote JDBC PostgreSQL | 42.7.14 | BSD-2-Clause | compatible |
| Apache POI (classeurs Excel), SparseBitSet | 5.4.1, 1.3 | Apache-2.0 | compatible |
| curvesapi (dépendance d'Apache POI) | 1.08 | BSD | compatible |
| Azure SDK pour Java (`azure-identity`, `azure-identity-extensions`, `azure-security-keyvault-secrets`, `azure-core`), MSAL4J | 1.19.0, 1.3.1, 4.13.1, 1.61.0, 1.26.0 | MIT | compatible |
| SLF4J, Checker Framework (annotations) | 2.0.18, 3.55.1 | MIT | compatible |
| Reactive Streams | 1.0.4 | MIT-0 | compatible |
| Logback | 1.5.34 | EPL-2.0 ou LGPL-2.1, au choix | compatible (au titre de la LGPL-2.1) |
| JNA | 5.13.0, 5.17.0 | LGPL-2.1-or-later ou Apache-2.0, au choix | compatible |
| Jakarta Annotations, Jakarta Transactions | 2.1.1, 2.0.1 | EPL-2.0 ou GPL-2.0 avec l'exception « Classpath » | compatible (exception « Classpath ») |
| Jakarta Persistence | 3.1.0 | EPL-2.0 ou EDL-1.0 (BSD-3-Clause), au choix | compatible (au titre de l'EDL-1.0) |
| JAXB, Jakarta Activation, Angus Activation, istack | 4.0.9, 2.1.4, 2.0.3, 4.1.2 | EDL-1.0 (BSD-3-Clause) | compatible |
| ANTLR (exécution), ASM | 4.13.2, 9.7.1 | BSD-3-Clause | compatible |
| HdrHistogram, LatencyUtils | 2.2.2, 2.0.3 | CC0-1.0 (domaine public) ou BSD-2-Clause | compatible |
| **AspectJ Weaver** (amené par `spring-aspects`, dépendance de `spring-boot-starter-data-jpa` ; l'application ne s'en sert pas) | 1.9.25.1 | EPL-2.0, sans licence secondaire | couvert par une permission additionnelle : voir ci-dessous |

Non livrés (construction et tests seulement) : H2 Database (MPL-2.0 ou EPL-1.0 ; base locale et tests), JUnit,
Mockito, AssertJ, Spring Test.

**AspectJ Weaver.** La Free Software Foundation tient l'EPL-2.0, quand aucune « licence secondaire » n'est déclarée,
pour incompatible avec la GPL et l'AGPL dans une même œuvre. Cette bibliothèque est placée à côté de l'application
dans le jar, sans y être modifiée, et l'application ne l'appelle pas. Les titulaires des droits accordent une
permission additionnelle (article 7 de l'AGPL) qui autorise à transmettre l'application avec elle : voir la section
« Licence » du README.

## Interface (code livré au navigateur)

| Composant | Version | Licence | Avec l'AGPL-3.0 |
|---|---|---|---|
| Angular (`@angular/common`, `compiler`, `core`, `forms`, `platform-browser`) | 19.2.25 | MIT | compatible |
| zone.js | 0.15.1 | MIT | compatible |
| RxJS | 7.8.2 | Apache-2.0 | compatible |
| tslib | 2.9.1 | 0BSD | compatible |

Outils de construction, non livrés : Angular CLI et `@angular-devkit/build-angular` (MIT), TypeScript (Apache-2.0).
Aucune police de caractères ni feuille de style tierce n'est embarquée.

**Icônes** (`frontend/src/app/icons/line-icons.ts`) : jeu de tracés au trait, dont plusieurs sont repris ou adaptés
de [Lucide](https://lucide.dev) (licence ISC) et de [Feather](https://feathericons.com) (licence MIT) :

```
ISC License

Copyright (c) 2026 Lucide Icons and Contributors

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
```

```
The MIT License (MIT)

Copyright (c) 2013-present Cole Bemis

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Application Android

| Composant | Version | Licence | Avec l'AGPL-3.0 |
|---|---|---|---|
| AndroidX (`core-ktx`, `activity-ktx`, `appcompat`, `webkit`, `work-runtime-ktx`) | 1.15.0, 1.9.3, 1.7.0, 1.12.1, 2.10.0 | Apache-2.0 | compatible |
| Bibliothèque standard Kotlin | 2.0.21 | Apache-2.0 | compatible |
| Firebase Cloud Messaging (`firebase-messaging` 24.1.0, par `firebase-bom`) | 33.7.0 | Apache-2.0 | compatible |
| **Services Google Play** (`play-services-base`, `-basement`, `-tasks`, `-cloud-messaging`, `-stats`, `firebase-iid-interop`, `firebase-measurement-connector`), amenés par Firebase Cloud Messaging | 17.x à 19.x | Android Software Development Kit License (non libre) | couvert par une permission additionnelle : voir ci-dessous |

**Services Google Play.** Ces bibliothèques ne sont pas libres. Sans `google-services.json` à la construction, elles
restent inactives (les notifications sont lues à l'ouverture de l'application), mais elles sont tout de même dans
l'APK. Les titulaires des droits accordent une permission additionnelle (article 7 de l'AGPL) qui autorise à
transmettre un APK qui les contient, sans avoir à en fournir les sources : voir la section « Licence » du README. Le
code source de l'application Android est publié sans restriction.

Outil de construction présent dans le dépôt, non livré dans l'APK : le lanceur Gradle
(`android/gradlew`, `gradlew.bat`, `android/gradle/wrapper/gradle-wrapper.jar`), licence Apache-2.0.

## Logos et icônes de l'application

Le logo et les icônes fournis (`frontend/public/logo.png`, `favicon.png`, `icons/`, icônes de l'application Android)
sont neutres, créés pour ce projet et couverts par la même licence que le code. Chaque association les remplace par
les siens (README, « Installer l'application pour votre association ») ; le nom et le logo qu'elle y met restent les
siens.
