# syntax=docker/dockerfile:1.7
# chat-widget (CF-61) — build widget.js (IIFE), phục vụ tĩnh bằng Caddy tại /widget/widget.js.

FROM node:26-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
RUN npm run build

FROM caddy:2.11-alpine
COPY Caddyfile /etc/caddy/Caddyfile
COPY --from=build /app/dist /srv
EXPOSE 80
