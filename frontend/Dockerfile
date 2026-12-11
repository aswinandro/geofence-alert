# syntax=docker/dockerfile:1.7
# Console image: the built static files served by unprivileged nginx (listens on 8080, runs as
# uid 101). Behind the load balancer; it has no configuration and no secret.

FROM --platform=$BUILDPLATFORM node:22.21.1-alpine3.22 AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
RUN npm run build

FROM nginxinc/nginx-unprivileged:1.28.1-alpine
COPY nginx/console.conf /etc/nginx/conf.d/default.conf
COPY nginx/security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 8080
