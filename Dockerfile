FROM node:24-slim
WORKDIR /app
COPY server/package.json server/package-lock.json ./
RUN npm ci --omit=dev
COPY server/src ./src
RUN mkdir /data && chown node /data
USER node
ENV DATA=/data PORT=29443 CERT=/run/secrets/cert KEY=/run/secrets/key
EXPOSE 29443
CMD ["node", "--disable-warning=ExperimentalWarning", "src/main.ts"]
