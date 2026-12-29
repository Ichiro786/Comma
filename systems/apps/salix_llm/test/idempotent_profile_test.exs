defmodule SalixLlm.IdempotentProfileTest do
  @moduledoc """
  A provider that charges every request it receives (a Custom Profile with
  `idempotency_key`): each request names itself and none is sent twice. Also
  the connection test a member runs before saving such a Profile.
  """
  use SystemsClock.Case, async: false

  import ExUnit.CaptureLog

  alias SalixLlm.{ConnectionTest, Provider}

  @key "sk-member-secret-0123456789"

  defmodule Endpoint do
    @moduledoc false
    import Plug.Conn
    use Agent

    def start_link(_), do: Agent.start_link(fn -> %{requests: [], answers: []} end)
    def answer(server, answers), do: Agent.update(server, &%{&1 | answers: answers})
    def requests(server), do: Agent.get(server, &Enum.reverse(&1.requests))

    def init(server), do: server

    def call(conn, server) do
      {:ok, body, conn} = read_body(conn)

      {status, type, answer} =
        Agent.get_and_update(server, fn %{answers: answers} = state ->
          {answer, rest} =
            case answers do
              [answer | rest] -> {answer, rest}
              [] -> {ok(), []}
            end

          request = %{path: conn.request_path, headers: Map.new(conn.req_headers), body: body}
          {answer, %{state | answers: rest, requests: [request | state.requests]}}
        end)

      conn |> put_resp_content_type(type) |> send_resp(status, answer)
    end

    def ok, do: json(200, %{"choices" => [%{"message" => %{"content" => "ok"}}]})
    def json(status, body), do: {status, "application/json", Jason.encode!(body)}

    def events(events) do
      lines = Enum.map(events, &["data: ", Jason.encode!(&1), "\n\n"])
      {200, "text/event-stream", IO.iodata_to_binary([lines, "data: [DONE]\n\n"])}
    end
  end

  setup do
    {:ok, _started} = Application.ensure_all_started(:req)
    server = start_supervised!({Endpoint, []})

    bandit =
      start_supervised!(
        {Bandit,
         plug: {Endpoint, server},
         port: 0,
         startup_log: false,
         thousand_island_options: [num_acceptors: 2]},
        id: :idempotent_profile_endpoint
      )

    {:ok, {_ip, port}} = ThousandIsland.listener_info(bandit)
    {:ok, server: server, url: "http://127.0.0.1:#{port}/v1"}
  end

  defp profile(url, extra \\ %{}) do
    Map.merge(
      %{
        "protocol" => "chat_completions",
        "base_url" => url,
        "api_key" => @key,
        "model" => "my-model",
        "idempotency_key" => true
      },
      extra
    )
  end

  defp ask(opts), do: Provider.complete([%{role: "user", content: "hello"}], [], opts)

  test "each request carries a new Idempotency-Key and the Profile's headers",
       %{server: server, url: url} do
    opts = profile(url, %{"default_headers" => %{"x-team" => "blue"}})

    assert {:final, "ok"} = ask(opts)
    assert {:final, "ok"} = ask(opts)

    assert [first, second] = Endpoint.requests(server)
    assert first.headers["authorization"] == "Bearer " <> @key
    assert first.headers["x-team"] == "blue"
    assert byte_size(first.headers["idempotency-key"]) >= 32
    assert first.headers["idempotency-key"] != second.headers["idempotency-key"]
  end

  test "a failed request is sent once, is final, and never logs the key",
       %{server: server, url: url} do
    Endpoint.answer(server, [Endpoint.json(503, %{"error" => %{"message" => "busy"}})])

    {result, log} = with_log(fn -> ask(profile(url)) end)

    assert {:error, %{"status" => 503, "retryable" => false, "no_retry" => true}} = result
    assert [_only] = Endpoint.requests(server)
    refute log =~ @key
    refute inspect(result) =~ @key
  end

  test "a failed stream is sent once", %{server: server, url: url} do
    Endpoint.answer(server, [Endpoint.json(500, %{"error" => %{"message" => "broke"}})])

    assert {:error, %{"status" => 500, "no_retry" => true}} =
             Provider.complete_stream(
               [%{role: "user", content: "hello"}],
               [],
               fn _ -> :ok end,
               profile(url, %{"protocol" => "responses"})
             )

    assert [_only] = Endpoint.requests(server)
  end

  test "reasoning and tool calls stream through", %{server: server, url: url} do
    delta = fn delta -> %{"choices" => [%{"index" => 0, "delta" => delta}]} end

    Endpoint.answer(server, [
      Endpoint.events([
        delta.(%{"reasoning_content" => "weighing it"}),
        delta.(%{
          "tool_calls" => [
            %{
              "index" => 0,
              "id" => "call_1",
              "type" => "function",
              "function" => %{"name" => "lookup", "arguments" => "{\"q\":"}
            }
          ]
        }),
        delta.(%{"tool_calls" => [%{"index" => 0, "function" => %{"arguments" => "\"cats\"}"}}]}),
        %{"choices" => [%{"index" => 0, "delta" => %{}, "finish_reason" => "tool_calls"}]}
      ])
    ])

    owner = SystemsRuntime.Proc.self()

    opts =
      profile(url, %{
        "on_reasoning_delta" => &SystemsRuntime.Proc.send(owner, {:reasoning, &1})
      })

    result =
      Provider.complete_stream(
        [%{role: "user", content: "hello"}],
        [%{"name" => "lookup", "description" => "Look up", "input_schema" => %{}}],
        fn _ -> :ok end,
        opts
      )

    assert inspect(result) =~ "lookup"
    assert inspect(result) =~ "cats"
    assert_received {:reasoning, reasoning}
    assert inspect(reasoning) =~ "weighing it"
  end

  describe "the connection test" do
    defp check(url, extra \\ %{}) do
      ConnectionTest.run(
        Map.merge(
          %{
            "base_url" => url,
            "api_key" => @key,
            "model" => "my-model",
            "protocol" => "chat_completions",
            "idempotency_key" => true
          },
          extra
        )
      )
    end

    test "one request answers for a working Profile", %{server: server, url: url} do
      assert {:ok, %{"ok" => true}} = check(url)
      assert [request] = Endpoint.requests(server)
      assert request.path == "/v1/chat/completions"
      assert request.headers["idempotency-key"]
      assert Jason.decode!(request.body)["model"] == "my-model"
    end

    test "names what the provider refused, without the key", %{server: server, url: url} do
      for {status, reason} <- [
            {401, "unauthorized"},
            {402, "payment_required"},
            {409, "conflict"},
            {429, "rate_limited"},
            {503, "unavailable"}
          ] do
        message = "refused #{@key}"
        Endpoint.answer(server, [Endpoint.json(status, %{"error" => %{"message" => message}})])

        assert {:ok, %{"ok" => false, "reason" => ^reason, "status" => ^status} = answer} =
                 check(url)

        assert answer["detail"] == "refused •••"
      end

      assert length(Endpoint.requests(server)) == 5
    end

    test "refuses a request it cannot make", %{url: url} do
      assert {:error, :invalid_model_configuration} = check(url, %{"model" => ""})

      assert {:error, :invalid_model_configuration} =
               check(url, %{"headers" => %{"Authorization" => "Bearer other"}})
    end
  end
end
