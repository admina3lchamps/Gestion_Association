# ==============================================================================
# Stage 1 : Build du frontend Angular
# ==============================================================================
# Node 26 (LTS) : Angular 22 exige Node ^22.22.3, ^24.15.0 ou >=26. Corepack n'est plus livré avec Node depuis la
# version 25 : pnpm s'installe par npm, à la version du champ « packageManager » de frontend/package.json.
FROM node:26-alpine AS frontend-build
WORKDIR /workspace/frontend
RUN npm install -g pnpm@12.23.0
COPY frontend/package.json frontend/pnpm-lock.yaml frontend/pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile
COPY frontend/ ./
RUN pnpm run build

# ==============================================================================
# Stage 2 : Build du backend Spring Boot (inclut le bundle Angular dans /static)
# ==============================================================================
FROM maven:3.10-eclipse-temurin-25 AS backend-build
WORKDIR /workspace/backend
COPY backend/pom.xml ./
RUN mvn dependency:go-offline -B
COPY README.md /workspace/README.md
COPY backend/src ./src
COPY --from=frontend-build /workspace/frontend/dist/gestion-association-frontend/browser ./src/main/resources/static
# Licences des bibliothèques livrées au navigateur (extraites par le build Angular), servies avec l'interface
COPY --from=frontend-build /workspace/frontend/dist/gestion-association-frontend/3rdpartylicenses.txt ./src/main/resources/static/3rdpartylicenses.txt
# Fichiers propres à l'installation (scripts/installation.sh : liste fermée), posés dans backend/src/installation/ par
# deploy.sh le temps de la construction : recopiés par-dessus les ressources, dans l'image seulement. Sans eux : rien.
RUN if [ -d src/installation ]; then cp -R src/installation/. src/main/resources/ && rm -rf src/installation; fi
RUN mvn clean package -DskipTests -B

# ==============================================================================
# Stage 3 : Image d'exécution légère et sécurisée pour Azure Container Apps
# ==============================================================================
FROM eclipse-temurin:25-jre-alpine
WORKDIR /app

# Logiciel libre (LICENSE) : licence et dépôt du code source, lisibles sur l'image
LABEL org.opencontainers.image.licenses="AGPL-3.0-only" \
      org.opencontainers.image.source="https://github.com/admina3lchamps/Gestion_Association"

# Version de l'application (fichier VERSION, incrémentée à chaque déploiement par scripts/azure/deploy.sh),
# lue par l'application dans ORG_VERSION
ARG APP_VERSION=dev
ENV ORG_VERSION=$APP_VERSION

# Utilisateur non-root pour la sécurité sur Azure
RUN addgroup -S app && adduser -S app -G app && mkdir -p /app/data && chown -R app:app /app

COPY --from=backend-build /workspace/backend/target/gestion-association-backend-1.0.0.jar /app/app.jar
RUN chown -R app:app /app

USER app
EXPOSE 8080
ENV PORT=8080

# Mémoire Java : 60 % de celle du conteneur (par défaut 25 %, soit 256 Mo pour 1 Gi : trop juste quand le bloc-notes
# contient beaucoup d'images, car l'Historique compare l'état des tables avant et après chaque écriture).
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "/app/app.jar"]
