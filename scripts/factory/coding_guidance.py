"""Static coding advice. Task data selects hints but never supplies instructions."""
import json
import re
import sys


REUSE = (
    "Reuse Ladder. Перед новою реалізацією перевір наявний код проєкту, потім API платформи "
    "й стандартну бібліотеку, далі прямі залежності модуля. Обери найпростіший сумісний варіант "
    "у межах задачі та доступу. Якщо потрібне нове рішення, назви конкретну прогалину."
)
VALUES = (
    "Якщо поле допускає 0, false або порожній рядок, зістав відсутнє значення з допустимим "
    "за контрактом цього поля. Перевір обидва випадки."
)
WRITES = (
    "Для змін стану звір, що побачить читач після відмови запису й повторної спроби. "
    "Розрізняй локальне збереження, очікування синхронізації та підтвердження."
)

# Match task vocabulary, not arbitrary fields in the execution envelope.
VALUE_TASK = re.compile(
    r"\b(?:parse\w*|decod\w*|serializ\w*|deserializ\w*|fallback|nullable|missing|undefined|null|false|zero|"
    r"парс\w*|декоду\w*|серіаліз\w*|десеріаліз\w*|нуль\w*|за замовчуванням|(?:відсутн|порожн)\w* (?:пол|значен|ряд|спис)\w*|empty (?:field|string|list)|filter\w*|фільтр\w*)\b"
)
WRITE_TASK = re.compile(
    r"\b(?:persist\w*|sav(?:e[ds]?|ing)|writ(?:e[s]?|ing)|cache[ds]?|sync(?:hroni[sz]\w*|ing|ed)?|"
    r"зберегти|збереж\w*|зберіга\w*|запис даних|відмов\w* запису|запис(?:ати|увати|ує\w*)|кеш\w*|синхроніз\w*)\b"
)


def guidance(stage, text, criteria=None):
    lines = []
    if stage in ("implement", "review-standards"):
        lines.append(REUSE)
    if stage in ("implement", "review-spec"):
        parts = [text]
        if isinstance(criteria, (list, tuple)):
            for item in criteria:
                if isinstance(item, dict):
                    parts.extend(str(item.get(key, "")) for key in ("text", "statement", "title"))
                elif isinstance(item, str):
                    parts.append(item)
        topic = "\n".join(parts).casefold()
        if VALUE_TASK.search(topic):
            lines.append(VALUES)
        if WRITE_TASK.search(topic):
            lines.append(WRITES)
    return "\n".join(lines)


if __name__ == "__main__":
    issue = json.load(sys.stdin)
    print(guidance("implement", f"{issue['title']}\n{issue.get('body') or ''}"))
