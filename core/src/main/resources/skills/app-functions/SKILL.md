---
name: app-functions
display: Built-in app functions
description: Built-in directly callable functions (AppFunctions) that apps provide on Android 16+, used instead of tapping through the UI whenever available
aliases: ["AppFunctions", "app function", "app functions"]
terms: ["AppFunctions", "app_function", "app functions", "without tapping the UI", "run in background", "device status"]
---
## Entry

On Android 16 (SDK 36) and above, some apps declare directly callable functions (AppFunctions): the system launches the app in the background to run them, with no UI opened, and returns the result directly. Before operating an app, first check whether it has a suitable function; if not, or the phone is below Android 16, operate the UI as usual.

## Steps

1. **Find functions**: use `phone_system_command` to run `cmd app_function list-app-functions --package <package name>`. The output lists each function's id (shaped like `<package>#<function>`), parameters, and return value. If you do not know the package name, look it up by app name first.
2. **Pick a function**: only pick a function whose description clearly completes this step. Read-only and lookup functions (`get*`, `search*`, `list*`) can be used directly; functions that change data or settings get the same treatment as doing the same thing in the UI: do not make changes the user did not ask for.
3. **Run it**: `cmd app_function execute-app-function --package <package name> --function '<function id>' --parameters '<JSON parameters>'`. Write parameters as one line of JSON per the description, wrapped in single quotes.
4. **Check the result**: the return value is structured; on error, read the error message, fix the parameters, and retry once -- if that fails, go back to operating the UI.

## Common pitfalls

- `cmd app_function` does not exist or the list is empty: the phone is below Android 16, or the app provides no functions; go straight to the UI instead of retrying different spellings.
- Write the full function id (with package name and `#`); parameter names and types must match the description.
- Functions run only in the background; you will see no change on screen. Do not re-run just because the UI looks unchanged.
- For apps the user has forbidden Shiina to access, do not call their functions either.

## What counts as done (verification evidence)

The function returns successfully, and what it returns (or a further read-only call) proves this step was completed; open the app and look when needed.

## When to stop and hand over to the user

When a required parameter is known only to the user (account, amount, recipient with several possibilities), or the action is irreversible -- payment, deletion, and the like -- ask the user first.
