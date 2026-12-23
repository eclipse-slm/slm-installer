# MinIO no longer ships open-source builds, so the S3 client comes from SILO, the
# community-maintained MinIO fork (pgsty/silo). Its image bundles mcli as a static
# binary for amd64 and arm64; install it under the name mc used by the playbooks.
# The version is in the FROM line itself (no ARG). Dependabot does not recognise the tag format, so
# .github/workflows/silo-version.yml sets it to the version of slm-stack/silo each week.
FROM docker.io/pgsty/silo:RELEASE.2026-11-12T00-00-00Z AS silo

FROM ghcr.io/eclipse-slm/ansible:2.22.1

ENV INSTALLER_WORKING_DIR=/ansible/installer/src \
	INSTALLER_PLAYBOOK=install.yml \
	INSTALLER_UNINSTALL_WORKING_DIR=/ansible/installer/src \
	INSTALLER_UNINSTALL_PLAYBOOK=uninstall.yml \
	INSTALLER_ENV_FILE=/env/env.yml \
	INSTALLER_RUNNER_MODE=subprocess \
	INSTALL_DIRECTORY=/opt/eclipse-slm

COPY --from=silo /usr/bin/mcli /usr/local/bin/mc
RUN /usr/local/bin/mc --version

WORKDIR /app/backend

COPY backend /app/backend
# The base image (Ubuntu 26.04) ships typing_extensions 4.15 as a Debian package, which pip cannot
# uninstall (no RECORD file); pydantic needs >= 4.16. Install the newer one next to it under
# /usr/local, which comes first on sys.path, then the backend.
RUN pip install --no-cache-dir --ignore-installed typing-extensions \
 && pip install --no-cache-dir -e .

WORKDIR /app
COPY backend/entrypoint-api.sh /app/entrypoint-api.sh
RUN chmod +x /app/entrypoint-api.sh

COPY ansible /ansible/installer/src
# Images built on this one add the features they offer in the UI as files in /env/features.d (see backend/features.yml)
RUN mkdir -p /env/features.d && touch /env/env.override.yml

RUN ansible-galaxy install -r /ansible/installer/src/requirements.yml

WORKDIR /app

# Keep the version used by the playbooks in sync with the image tag. Empty means
# "fall back to backend.version.DEFAULT_SLM_VERSION", the only hardcoded value.
ARG SLM_VERSION=""
ENV INSTALLER_FIXED_SLM_VERSION=${SLM_VERSION}

EXPOSE 8080

ENTRYPOINT ["/app/entrypoint-api.sh"]
