# T04 multi-stage frontend image: Vite production build -> Nginx static SPA.
FROM node:24-alpine AS build

ARG NPM_REGISTRY=https://registry.npmjs.org/

WORKDIR /app

RUN npm install -g pnpm@12.30.1 --registry "${NPM_REGISTRY}" \
    && pnpm config set registry "${NPM_REGISTRY}"

COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile

COPY . .
RUN pnpm build

FROM nginx:1.27-alpine

COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html

EXPOSE 80

HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=5 \
  CMD wget -q -O /dev/null http://127.0.0.1/ || exit 1
