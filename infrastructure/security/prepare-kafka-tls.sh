#!/usr/bin/env bash

set -euo pipefail
umask 077

ROOT="$(git rev-parse --show-toplevel)"
DIR="$ROOT/.env.security/kafka"

if [[ -e "$DIR/ca.key" ]]; then
    echo "Existing Kafka CA found. Refusing to overwrite identities." >&2
    exit 1
fi

mkdir -p "$DIR"

openssl req -x509 -newkey rsa:3072 -nodes \
    -keyout "$DIR/ca.key" -out "$DIR/ca.crt" \
    -days 365 -sha256 -subj "/CN=wusd-local-kafka-ca"

printf '%s' "$(openssl rand -hex 24)" > "$DIR/password"

for identity in kafka bank bridge exporter; do
    ID_DIR="$DIR/$identity"
    mkdir -p "$ID_DIR"

    openssl req -newkey rsa:3072 -nodes \
        -keyout "$ID_DIR/client.key" \
        -out "$ID_DIR/client.csr" \
        -subj "/CN=$identity"

    if [[ "$identity" == "kafka" ]]; then
        cat > "$ID_DIR/extensions.cnf" <<'EOF'
basicConstraints=CA:FALSE
keyUsage=digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth,clientAuth
subjectAltName=DNS:kafka,DNS:kafka.wusd,DNS:kafka.wusd.svc,DNS:kafka.wusd.svc.cluster.local,DNS:localhost
EOF
    else
        cat > "$ID_DIR/extensions.cnf" <<'EOF'
basicConstraints=CA:FALSE
keyUsage=digitalSignature,keyEncipherment
extendedKeyUsage=clientAuth
EOF
    fi

    openssl x509 -req -in "$ID_DIR/client.csr" \
        -CA "$DIR/ca.crt" -CAkey "$DIR/ca.key" -CAcreateserial \
        -out "$ID_DIR/client.crt" -days 90 -sha256 \
        -extfile "$ID_DIR/extensions.cnf"

    openssl pkcs12 -export \
        -in "$ID_DIR/client.crt" -inkey "$ID_DIR/client.key" \
        -certfile "$DIR/ca.crt" -name "$identity" \
        -out "$ID_DIR/identity.p12" -passout "file:$DIR/password"

    keytool -importcert -noprompt -alias wusd-ca \
        -file "$DIR/ca.crt" \
        -keystore "$ID_DIR/trust.p12" -storetype PKCS12 \
        -storepass:file "$DIR/password"

    if [[ "$identity" == "kafka" ]]; then
        PASSWORD="$(cat "$DIR/password")"

        cat > "$ID_DIR/admin.properties" <<EOF
security.protocol=SSL
ssl.keystore.type=PKCS12
ssl.keystore.location=/etc/kafka-tls/identity.p12
ssl.keystore.password=$PASSWORD
ssl.key.password=$PASSWORD
ssl.truststore.type=PKCS12
ssl.truststore.location=/etc/kafka-tls/trust.p12
ssl.truststore.password=$PASSWORD
ssl.endpoint.identification.algorithm=https
EOF

        kubectl -n wusd create secret generic kafka-tls-l23 \
            --from-file="$ID_DIR/identity.p12" \
            --from-file="$ID_DIR/trust.p12" \
            --from-file="$ID_DIR/admin.properties" \
            --from-file=password="$DIR/password"

        unset PASSWORD

    elif [[ "$identity" == "exporter" ]]; then

        kubectl -n wusd create secret generic exporter-kafka-tls-l23 \
            --from-file="$ID_DIR/client.crt" \
            --from-file="$ID_DIR/client.key" \
            --from-file=ca.crt="$DIR/ca.crt"

    else

        kubectl -n wusd create secret generic "$identity-kafka-tls-l23" \
            --from-file="$ID_DIR/identity.p12" \
            --from-file="$ID_DIR/trust.p12" \
            --from-file=password="$DIR/password"
    fi
done

echo "Local Kafka TLS identities provisioned."
