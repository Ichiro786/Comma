defmodule SalixAgent.NoInstanceModelTest do
  @moduledoc """
  A deployment with no platform model, and a member's own Custom Profile that
  sends extra headers and an Idempotency-Key.
  """
  use SystemsClock.Case, async: false

  alias SalixAgent.{AccountPool, Control, LlmResolver}
  alias SalixStore.S3

  setup do
    previous = SystemsRuntime.fetch_env(:salix_agent, :llm_resolver)
    SystemsRuntime.put_env(:salix_agent, :llm_resolver, Salix.Bindings.AgentLlmResolver)
    if SystemsRuntime.Proc.whereis(S3.Fake), do: S3.Fake.reset(), else: start_supervised!(S3.Fake)

    on_exit(fn ->
      SalixAgent.TestSupport.stop_all_agents()

      case previous do
        {:ok, value} -> SystemsRuntime.put_env(:salix_agent, :llm_resolver, value)
        :error -> SystemsRuntime.delete_env(:salix_agent, :llm_resolver)
      end
    end)

    agent_id = SalixAgent.TestSupport.new_agent_id()
    agent = SalixAgent.TestSupport.create_control_agent!(agent_id, %{role: "router"})
    {:ok, agent: agent, tenant: agent["tenant_id"]}
  end

  test "a request of an Agent with no model stops as model_unavailable", %{agent: agent} do
    SalixStore.S3.delete(SalixStore.Keys.ctl_system_platform_models())
    assert {:ok, llm} = LlmResolver.resolve_runtime(agent["agent_id"])

    assert {:error,
            %{
              "error_class" => "billing_unavailable",
              "reason" => "model_unavailable",
              "retryable" => false
            }} = AccountPool.dispatch(llm, fn _ -> flunk("there is no model to ask") end)
  end

  test "a Custom Profile's headers and idempotency go with its requests and survive a new key",
       %{agent: agent, tenant: tenant} do
    {:ok, profile} =
      AccountPool.create(tenant, %{
        "credential_kind" => "provider_api_key",
        "source" => "custom",
        "api_key" => "sk-first-0123456789",
        "base_url" => "https://llm.example.com/v1",
        "protocol" => "chat_completions",
        "models" => ["my-model"],
        "headers" => %{"x-team" => "header-value-0123"},
        "idempotency_key" => true
      })

    assert %{"header_names" => ["x-team"], "idempotency_key" => true} = profile
    # A runtime retries on its own, so none may use this key.
    assert profile["compatible_runtimes"] == []
    refute inspect(profile) =~ "header-value"

    choice = %{
      "kind" => "catalog",
      "model" => "my-model",
      "profile_id" => profile["id"],
      "allow_paid" => true
    }

    {:ok, configured} = Control.configure(agent["agent_id"], %{"model" => choice}, tenant)
    owner = SystemsRuntime.Proc.self()

    sent = fn ->
      {:ok, llm} = LlmResolver.resolve_runtime(agent["agent_id"], configured)

      AccountPool.dispatch(llm, fn opts ->
        SystemsRuntime.Proc.send(
          owner,
          {:sent, Map.new(opts, fn {k, v} -> {to_string(k), v} end)}
        )

        {:final, "ok"}
      end)

      assert_received {:sent, opts}
      opts
    end

    first = sent.()
    assert first["api_key"] == "sk-first-0123456789"
    assert first["default_headers"]["x-team"] == "header-value-0123"
    assert first["idempotency_key"] == true

    {:ok, rekeyed} =
      AccountPool.update(tenant, profile["id"], %{
        "api_key" => "sk-second-0123456789",
        "version" => profile["version"]
      })

    second = sent.()
    assert second["api_key"] == "sk-second-0123456789"
    assert second["default_headers"]["x-team"] == "header-value-0123"

    {:ok, _} =
      AccountPool.update(tenant, profile["id"], %{
        "headers" => %{},
        "idempotency_key" => false,
        "version" => rekeyed["version"]
      })

    third = sent.()
    assert third["api_key"] == "sk-second-0123456789"
    refute Map.has_key?(third["default_headers"] || %{}, "x-team")
    refute third["idempotency_key"]
  end

  test "headers that would replace the request's own are refused", %{tenant: tenant} do
    attrs = %{
      "credential_kind" => "provider_api_key",
      "source" => "custom",
      "api_key" => "sk-first-0123456789",
      "base_url" => "https://llm.example.com/v1",
      "protocol" => "chat_completions",
      "models" => ["my-model"]
    }

    for headers <- [%{"Authorization" => "x"}, %{"x-a" => "one\r\ntwo"}, %{"bad name" => "x"}] do
      assert {:error, :invalid_input} =
               AccountPool.create(tenant, Map.put(attrs, "headers", headers))
    end

    assert {:error, :invalid_input} =
             AccountPool.create(tenant, %{
               "credential_kind" => "provider_api_key",
               "source" => "openai",
               "api_key" => "sk-openai-0123456789",
               "idempotency_key" => true
             })
  end
end
