# Contributing

Thanks for helping. RafiqSham is maintained by one person, so replies can take a while.

- **Found a bug or have an idea?** [Open an issue](https://github.com/ahmadmhmdsy/Rafiq/issues/new/choose).
  Remove keys, tokens, pairing links and your server address first.
- **Found a security problem?** Report it privately. See [SECURITY.md](SECURITY.md).
- **Planning a bigger change?** Open an issue before you write it.

## Make a change

1. Read [docs/blueprint](docs/blueprint/) for the design. Changes to `server/rafiq/contracts/`,
   `contracts/fixtures/` or `docs/blueprint/contracts.md` need the maintainer's agreement first.
2. Add tests for what you change.
3. Run the checks:

   ```powershell
   cd server
   uv run ruff check .
   uv run pytest -q
   ```

   ```powershell
   cd android
   .\gradlew.bat testDebugUnitTest lintDebug
   ```

4. Add a line to [CHANGELOG.md](CHANGELOG.md) if people will notice the change.
5. Open a pull request. The same checks run there.

Contributions are accepted under the [Apache-2.0 license](LICENSE).
