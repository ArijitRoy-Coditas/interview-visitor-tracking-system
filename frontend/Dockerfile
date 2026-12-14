# Build the Vite/React SPA, then serve it with nginx (which also proxies /api and /actuator to the backend).
# NOTE: docker-compose.yml builds with `network: host` (container DNS for the build is broken on the dev machine).

FROM node:20 AS build
WORKDIR /web
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build

FROM nginx:alpine
# nginx.conf.template is rendered to /etc/nginx/conf.d/default.conf at start-up (envsubst of NGINX_PORT, BACKEND_URL)
ENV NGINX_PORT=80 BACKEND_URL=http://backend:8080
COPY nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /web/dist /usr/share/nginx/html
EXPOSE 80
HEALTHCHECK --interval=15s --timeout=3s --retries=5 \
  CMD wget -qO- http://127.0.0.1:${NGINX_PORT}/ >/dev/null || exit 1
