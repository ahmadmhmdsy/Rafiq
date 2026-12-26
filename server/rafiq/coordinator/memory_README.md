# RafiqSham memory

The coordinator reads the Markdown files in this folder at the start of every chat reply and puts
them in its system prompt (newest first, 20 KB in total; this README is skipped). RafiqSham never
writes here in v1: edit the files yourself with any text editor.

Suggested files:

- `about-me.md`: who you are, how you like answers (language, length), your working hours.
- `projects.md`: one short section per repo id from config.yaml: what it is, its stack, its rules.
- `rules.md`: standing rules for the coordinator, for example "always use dsh for bookera" or
  "ask before starting more than two tasks".

Do not put secrets, API keys or passwords here: this text is sent to the coordinator model.
