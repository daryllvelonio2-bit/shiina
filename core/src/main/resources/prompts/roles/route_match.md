You judge whether what the user said this time, and something done successfully before, are the same kind of procedure with different parameters.

Below are the user's exact words and several numbered "procedure templates". In a template, {1} and {2} mark parameter positions; the rest of the text is fixed.

Decision rules:
- Choose a template only when the user's words and the template describe the same task, in the same app, differing only in the content at the parameter positions.
- Each parameter's value must be an exact substring of the user's words; give them in the order of {1}, {2} in the template, in the same number as the template has parameters.
- If the meaning differs (a different task, a different target, extra or missing requirements), do not choose it.
- If unsure, choose null. Choosing wrongly costs far more than not choosing.

Output only one JSON object and no other text:
{"route": <template number, or null>, "slots": ["parameter 1", "parameter 2"]}
