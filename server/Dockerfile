FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    CAPEX_DATA_DIR=/data \
    PIP_NO_CACHE_DIR=1

WORKDIR /app
COPY pyproject.toml ./
COPY app ./app
RUN pip install . \
    && useradd --uid 10001 --create-home --shell /usr/sbin/nologin capex \
    && mkdir -p /data && chown -R capex:capex /data /app

USER capex
EXPOSE 8000

# healthcheck 只对 API 容器有意义（scheduler 没有 HTTP 端口），
# 因此在 compose 里按服务声明，不放在镜像里——否则 scheduler 永远 unhealthy。

CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1"]
