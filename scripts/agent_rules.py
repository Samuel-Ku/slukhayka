"""Machine-readable pin for the factory's operating rules.

`AGENTS.md` is the text agents read; this module is the copyable source the
guard test compares against it and the mutation witness edits. Keep the two
in agreement: a change to a rule belongs in both, deliberately.
"""

HEADING = "## Operating rules"

RULES = (
    "1. Don't ask \"should I?\" about anything you can undo. Do it, then show me. Ask only before send, delete, buy or publish.",
    "2. Never say done without proof from the real thing: the run, the value, the diff.",
    "3. After 2 failed fixes, write down the assumption they share and test it before fix 3.",
    "4. Find the first place it went wrong and fix it there. Then fix every place with the same fault.",
    "5. Smallest change that works wins. No new layers unless I ask.",
    "6. Before you add anything, delete what's dead.",
    "7. Send big reads to a sub-Bot. Keep only short summaries in our chat.",
    "8. If I correct you twice, turn it into a check or a rule you can't skip.",
    "9. When waiting on a PR in T3, use watch_pull_request once and end the turn. On wake, verify the current head and checks. Never poll CI or renew a live watch.",
    "10. Let subagents report completion. Do not poll task_status or list_agents. Use task_status only after a delegated task wakes you. If no work remains, use the host's native wait or yield.",
)
