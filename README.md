# Codefarm

Codefarm's application code. Its infrastructure is in [codefarm-infra](https://github.com/medusa-software-hq/codefarm-infra).

Changes are proposed as pull requests and checked there.

## Local development

Run the service, then the frontend, and open the URL Vite prints:

```sh
task gradle:runService
task frontend:dev
```

The frontend's dev server stands in for the Gateway, forwarding `/api/*` to the service, which names a fixed caller locally instead of reading IAP's headers.

The question box asks the model the service is configured with (`codefarm.llm.*`): by default DeepSeek V4 Flash through OpenRouter. Locally, give the service an OpenRouter key before running it:

```sh
export CODEFARM_LLM_API_KEY=sk-or-...
```

`CODEFARM_LLM_BASE_URL` and `CODEFARM_LLM_MODEL` point it at another OpenAI-compatible API or model. In the cluster, the key is a file mounted from Secret Manager, named by `CODEFARM_LLM_API_KEY_FILE`.
