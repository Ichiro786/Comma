#!/usr/bin/env bash
# Server tests for the self-hosted paths: no instance model, custom model profiles, plugin OAuth, and
# computer enrollment.
# Needs Postgres on 127.0.0.1:5432 (postgres/postgres) and Redis on 127.0.0.1:6379.
set -euo pipefail
cd "$(dirname "$0")/../../systems"

# Every app's database first: a test run of one app starts the others it depends on.
MIX_ENV=test mix ecto.create --quiet
MIX_ENV=test mix ecto.migrate --quiet

MIX_ENV=test mix test \
  apps/salix_llm/test \
  apps/salix_agent/test/no_instance_model_test.exs \
  apps/salix_agent/test/standing_memory_test.exs \
  apps/salix_agent/test/guard_failure_reply_test.exs \
  apps/salix_store/test/config_json_test.exs \
  apps/salix_web/test/oauth_flow_test.exs \
  apps/salix_web/test/oauth_app_source_credentials_test.exs \
  apps/salix_web/test/plugin_setup_test.exs \
  apps/salix_web/test/plugin_system_e2e_test.exs \
  apps/salix_web/test/self_host_plugin_oauth_config_test.exs \
  apps/comma_web/test/comma_web_router_test.exs \
  apps/comma_web/test/proactive_direct_home_test.exs \
  apps/comma_web/test/plugin_connections_test.exs \
  apps/comma_web/test/station_endpoints_test.exs
