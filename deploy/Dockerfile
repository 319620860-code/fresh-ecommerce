# 鲜达生鲜 · 多目标镜像
#   target: web       Node mock + 前端产物（默认 profile）
#   target: nginx     nginx 静态入口（默认 profile）
#   target: backend   Spring Boot fat jar + 同一份前端产物（profile: full）
#
# 构建上下文必须是仓库根目录（frontend 的 prebuild 要读 ../web-preview/products）：
#   docker compose -f deploy/docker-compose.yml build
# syntax=docker/dockerfile:1

# Node 22：预渲染脚本用内置 WebSocket 直连 Chrome CDP，20 需要额外依赖
ARG NODE_VERSION=22

# ---------------------------------------------------------------- 前端构建
FROM node:${NODE_VERSION}-alpine AS frontend
WORKDIR /build
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
# prebuild 固定读取 ../web-preview/products；postbuild 预渲染还需要完整 mock（server.js/lib/routes/data）
COPY web-preview/ /web-preview/
# postbuild 预渲染用无头 Chromium 抓取渲染后的 DOM；镜像构建阶段跳过预渲染，
# 避免为一次构建拉 Chromium（本地与发布机仍跑完整预渲染），dist 直接取 Vite 产物。
ENV PRERENDER=0
RUN npm run build

# ---------------------------------------------------------------- Node mock
FROM node:${NODE_VERSION}-alpine AS web
WORKDIR /app
ENV NODE_ENV=production
# 整份 web-preview 是自包含的：server.js + lib + routes + data/seed.js + products + promo
COPY web-preview/ ./
# 旧备份文件没有用途，且不会被任何路由引用
RUN rm -f index.html.old_b1 server.js.bak-thin-proxy
# 用同一份构建产物覆盖 web-preview 里自带的旧 index.html / assets
COPY --from=frontend /build/dist/ ./
RUN mkdir -p /app/data /app/uploads && chown -R node:node /app
USER node
EXPOSE 3000
CMD ["node", "server.js"]

# ---------------------------------------------------------------- nginx
FROM nginx:1.27-alpine AS nginx
COPY deploy/nginx.conf /etc/nginx/templates/default.conf.template
COPY deploy/nginx/security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY deploy/nginx/proxy-common.conf /etc/nginx/snippets/proxy-common.conf
COPY --from=frontend /build/dist/ /usr/share/nginx/html/
# 自毁 Service Worker 放在产物之后拷贝，避免被构建产物覆盖
COPY deploy/nginx/sw-kill.js /usr/share/nginx/html/sw.js
EXPOSE 80

# ---------------------------------------------------------------- Spring Boot
FROM maven:3.9-eclipse-temurin-21 AS backend-build
WORKDIR /src
COPY backend/pom.xml ./
RUN mvn -B -q -DskipTests dependency:go-offline
COPY backend/src ./src
COPY --from=frontend /build/dist /dist
# 与 nginx 用同一份产物，保证 index.html 里引用的 hash 名与 nginx 提供的 assets 一致
RUN rm -rf src/main/resources/static \
 && mkdir -p src/main/resources/static \
 && cp -a /dist/. src/main/resources/static/ \
 && mvn -B -q -DskipTests package

FROM eclipse-temurin:21-jre-alpine AS backend
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app \
 && mkdir -p /app/uploads /app/logs && chown -R app:app /app
COPY --from=backend-build /src/target/*.jar /app/app.jar
RUN chown app:app /app/app.jar
USER app
EXPOSE 8081
# MaxRAMPercentage=60：2G 机器上堆约 1.2G，给 MySQL/Redis/系统留余量；可用 JAVA_TOOL_OPTIONS 覆盖
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+UseSerialGC", "-Duser.timezone=Asia/Shanghai", "-jar", "/app/app.jar"]
