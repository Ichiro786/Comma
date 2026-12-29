defmodule SalixWeb.SelfHostPluginOAuthConfigTest do
  # Reads config/runtime.exs as a boot does, with the config.json a self-hosted server writes.
  use SystemsClock.Case, async: false

  @runtime Path.expand("../../../config/runtime.exs", __DIR__)

  @tag :tmp_dir
  test "config.json's plugin OAuth clients become the server's default apps", %{tmp_dir: dir} do
    previous = System.get_env("SALIX_CONFIG_PATH")

    on_exit(fn ->
      if previous,
        do: System.put_env("SALIX_CONFIG_PATH", previous),
        else: System.delete_env("SALIX_CONFIG_PATH")
    end)

    read = fn oauth ->
      path = Path.join(dir, "config.json")
      File.write!(path, Jason.encode!(%{"oauth" => oauth}))
      System.put_env("SALIX_CONFIG_PATH", path)
      config = Config.Reader.read!(@runtime, env: :test, target: :host)
      salix = Keyword.get(config, :salix_web, [])
      {salix[:default_oauth_apps], salix[:oauth_redirect_uris]}
    end

    client = fn provider ->
      %{
        "client_id" => "#{provider}-client",
        "client_secret" => "#{provider}-secret",
        "redirect_uri" => "https://salix.example.com/v1/oauth/#{provider}/callback"
      }
    end

    app = fn provider ->
      %{"client_id" => "#{provider}-client", "client_secret" => "#{provider}-secret"}
    end

    callback = &"https://salix.example.com/v1/oauth/#{&1}/callback"

    assert read.(%{"github" => client.("github")}) ==
             {%{"github" => app.("github")}, %{"github" => callback.("github")}}

    assert read.(%{"google" => client.("google")}) ==
             {%{"google" => app.("google")}, %{"google" => callback.("google")}}

    assert read.(%{"github" => client.("github"), "google" => client.("google")}) ==
             {%{"github" => app.("github"), "google" => app.("google")},
              %{"github" => callback.("github"), "google" => callback.("google")}}

    assert read.(%{}) == {nil, nil}
  end
end
