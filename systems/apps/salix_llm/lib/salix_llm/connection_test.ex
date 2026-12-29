defmodule SalixLlm.ConnectionTest do
  @moduledoc """
  One small request to a member's own endpoint, so that a wrong URL, key or
  model shows before the Profile is saved. It is sent once, with the Profile's
  own rules (`SalixAgent.ModelDiscovery.connection/1`, public destinations
  only), and the answer names what the provider said without its secrets.
  """

  alias SalixAgent.ModelDiscovery

  @fields ~w(base_url api_key protocol model headers idempotency_key)
  @timeout 30_000
  @detail_limit 300

  @doc """
  `{:ok, %{"ok" => true}}`, or `{:ok, %{"ok" => false, "reason" => reason}}`
  with the provider's HTTP `"status"` and message (`"detail"`) when it sent
  them. `{:error, reason}` when the request cannot be made at all.
  """
  def run(%{} = attrs) do
    with true <- Enum.all?(Map.keys(attrs), &(&1 in @fields)),
         model when is_binary(model) and byte_size(model) in 1..200 <- attrs["model"],
         {:ok, connection} <- ModelDiscovery.connection(Map.delete(attrs, "model")) do
      {:ok, probe(connection, model)}
    else
      {:error, reason} -> {:error, reason}
      _ -> {:error, :invalid_model_configuration}
    end
  end

  def run(_), do: {:error, :invalid_model_configuration}

  defp probe(connection, model) do
    opts = %{
      "protocol" => connection["protocol"],
      "base_url" => connection["base_url"],
      "model" => model,
      "api_key" => connection["api_key"] || "",
      "provider" => "custom",
      # The smallest limit every protocol accepts.
      "max_tokens" => 16,
      "default_headers" => connection["headers"],
      "idempotency_key" => connection["idempotency_key"],
      "transport_retry" => false,
      "receive_timeout" => @timeout
    }

    task =
      SystemsRuntime.Task.async(fn ->
        SalixLlm.Provider.complete([%{role: "user", content: "Reply with OK."}], [], opts)
      end)

    case SystemsClock.yield(task, @timeout) || SystemsRuntime.Task.shutdown(task, :brutal_kill) do
      {:ok, {:error, %{} = meta}} -> failure(meta, connection)
      {:ok, {:error, _}} -> %{"ok" => false, "reason" => "unreachable"}
      {:ok, _answer} -> %{"ok" => true}
      _ -> %{"ok" => false, "reason" => "timeout"}
    end
  end

  # The endpoint answered and the model ran; it only met the small limit.
  defp failure(%{"reason" => "output_token_limit"}, _connection), do: %{"ok" => true}

  defp failure(meta, connection) do
    status = meta["status"]

    %{"ok" => false, "reason" => reason(status)}
    |> put_present("status", status)
    |> put_present("detail", detail(meta["body"], connection))
  end

  defp reason(status) when status in [401, 403], do: "unauthorized"
  defp reason(402), do: "payment_required"
  defp reason(404), do: "not_found"
  defp reason(409), do: "conflict"
  defp reason(429), do: "rate_limited"
  defp reason(status) when is_integer(status) and status >= 500, do: "unavailable"
  defp reason(status) when is_integer(status), do: "rejected"
  defp reason(_), do: "unreachable"

  defp detail(body, connection) when is_binary(body) do
    message = provider_message(body)

    # A provider may echo the request back.
    [connection["api_key"] | Map.values(connection["headers"])]
    |> Enum.filter(&(is_binary(&1) and byte_size(&1) >= 4))
    |> Enum.reduce(message, &String.replace(&2, &1, "•••"))
    |> String.trim()
    |> String.slice(0, @detail_limit)
  end

  defp detail(_body, _connection), do: nil

  # The error keeps a JSON body as text, or as the printed form of its decoding.
  defp provider_message(body) do
    case Jason.decode(body) do
      {:ok, %{"error" => %{"message" => message}}} when is_binary(message) ->
        message

      {:ok, %{"error" => message}} when is_binary(message) ->
        message

      {:ok, %{"message" => message}} when is_binary(message) ->
        message

      _ ->
        case Regex.run(~r/"(?:message|error)" => "((?:[^"\\]|\\.)*)"/u, body) do
          [_, message] -> String.replace(message, ~S(\"), ~S("))
          nil -> body
        end
    end
  end

  defp put_present(map, _key, value) when value in [nil, ""], do: map
  defp put_present(map, key, value), do: Map.put(map, key, value)
end
