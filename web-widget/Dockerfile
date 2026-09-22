FROM smarttijara-web-widget AS base

FROM node:20-alpine

WORKDIR /app
COPY --from=base /app/node_modules ./node_modules
COPY package.json package-lock.json ./

COPY . .

# NEXT_PUBLIC_* values are inlined into the browser bundle at build time.
ARG NEXT_PUBLIC_API_URL
ENV NEXT_PUBLIC_API_URL=$NEXT_PUBLIC_API_URL

RUN test -n "$NEXT_PUBLIC_API_URL" || (echo "NEXT_PUBLIC_API_URL build arg is required" && exit 1)
RUN npm run build

EXPOSE 3000
CMD ["npm", "start"]
