# GLM 5.3 як запасний незалежний рев'юер

Codex-координатор може бути недоступний без токенів. Тоді Spec і Standards
огляди виконує **opencode-go/glm-5.3 (GLM 5.3)** через
`scripts/agent/glm-review.sh`; це заміна рев'юера, не заміна вердикту.

```sh
scripts/agent/glm-review.sh <PR> spec        # друкує тіло огляду
scripts/agent/glm-review.sh <PR> standards --post
scripts/review-pass.sh <PR>            # окремо, після двох PASS і зеленого CI
```

## Чому caveman

Огляд пише людина-читач у терміналі; кожен токен коштує. Prompt обмежений
~100 словами, відповідь — 20 рядками: заголовок, `ACn PASS/FAIL — file:line`,
`VERDICT`. Замір на #1869: 1.5k output і 431k cache проти 5.0k output і
833k–1.73m cache у попередніх GLM-сесій — **45–73 %** менше токенів.

## Межі

- **Не** ставить мітку й не виконує merge; `review-pass.sh` і `merge-pr.sh`
  лишаються єдиним шляхом.
- **Не** замінює другу незалежну рецензію: два окремі запуски (`spec`,
  `standards`) на точному head.
- **Не** змінює файли; `plan` agent і read-only prompt. Огляд не запускає
  Gradle — CI лишається джерелом істини.
- Scratch лежить у `~/.cache/slukhayka/glm-review`, не в `/tmp`: повний
  `/tmp` раніше давав нульовий export без помилки.
- Якщо head змінився — попередні огляди недійсні; запускай обидва заново.
