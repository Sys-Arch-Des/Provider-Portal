# Provider Portal web app: build with Node, serve with Nginx.
#   docker build -t provider-portal/web .
#   docker run -p 3000:80 provider-portal/web
# Build args (baked into the bundle): VITE_API_BASE_URL (default: same origin), VITE_USE_MOCK_API (default: true).
# Runtime env: API_UPSTREAM, where Nginx forwards /api (default: http://gateway:8080, the compose gateway).

FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
ARG VITE_API_BASE_URL=
ARG VITE_USE_MOCK_API=true
ENV VITE_API_BASE_URL=$VITE_API_BASE_URL \
    VITE_USE_MOCK_API=$VITE_USE_MOCK_API
RUN npm run build

FROM nginx:1.27-alpine
# The nginx image runs envsubst on /etc/nginx/templates/*.template at start-up, into /etc/nginx/conf.d/.
COPY nginx/default.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist /usr/share/nginx/html
ENV API_UPSTREAM=http://gateway:8080 \
    NGINX_RESOLVER=127.0.0.11
EXPOSE 80
HEALTHCHECK --interval=15s --timeout=3s --start-period=10s --retries=3 \
  CMD wget -q --spider http://127.0.0.1/healthz || exit 1
