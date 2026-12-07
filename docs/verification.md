# Проверка Bridge360

`mvn verify` запускает интеграционные тесты через HTTP. PostgreSQL для тестов поднимается отдельно от базы сервиса.

Последний прогон `mvn clean verify` завершился успешно. Прошли все 7 интеграционных тестов. При проверке отката PostgreSQL намеренно отклоняет сохранение второго пункта чек-листа. После ошибки статус остаётся `accepted`, число записей в истории сохраняется и частичных пунктов в базе нет. Повтор после снятия ограничения создаёт все четыре пункта.

## Результат демонстрационного прогона

На чистой базе PostgreSQL 17 с Java 17 скрипт `./scripts/demo.sh` выполнил следующие проверки.

| Проверка | Результат |
| --- | --- |
| Вакансия Java | Иван — 3, Анна — 2, Олег — 0 |
| Вакансия QA | Иван — 1, Олег — 1, Анна — 0. При одинаковой оценке первым идёт меньший ID |
| Изоляция компаний | «Бета» получает `403` при запросе вакансии «Альфы» |
| Переход без согласования | Подтверждение офера из `proposed` выдаёт `409` |
| Отклонение | Кандидатура Анны получила `rejected`, причина есть в истории |
| Выход и закрытие | Кандидатура Ивана получила `started`, вакансия закрылась отдельным запросом |
| Статус других кандидатур | Кандидатура Олега осталась в `proposed` после закрытия вакансии |
| Чек-лист | После офера создаются четыре пункта. Отметка доступна после закрытия вакансии |
| Сводка | Одна вакансия открыта, другая закрыта. По одной кандидатуре в статусах `proposed`, `rejected` и `started`. Для двух вакансий счётчики совпали с результатом SQL |

## Проверка перезапуска

Скрипт демонстрации печатает ID закрытой вакансии и кандидатуры со статусом `started`. Подставьте эти значения вместо `1` и `1`, если они отличаются. Нужны `curl` и `jq`.

```bash
set -euo pipefail
vacancy_id=1
application_id=1
base=http://127.0.0.1:8080/api
samples=$(mktemp -d)

snapshot() {
  local route
  for route in "/vacancies/$vacancy_id" /candidates "/vacancies/$vacancy_id/applications" \
    "/applications/$application_id/history" "/applications/$application_id/relocation-items" /analytics; do
    curl -fsS -H 'X-Role: recruiter' "$base$route" || return
    printf '\n'
  done | jq -sS .
}

snapshot > "$samples/before.json"
docker compose down
docker compose up -d --wait
snapshot > "$samples/after.json"
diff -u "$samples/before.json" "$samples/after.json"
```

При проверке ответы совпали после пересоздания контейнеров приложения и базы. Сохранились карточки, текущие статусы, история переходов и отметка чек-листа. Для сверки количества кандидатур с PostgreSQL выполните запрос из каталога проекта.

```bash
docker compose exec -T db psql -U bridge360 -d bridge360_case3 -c \
  'SELECT v.id AS vacancy_id, count(a.id) AS application_count
   FROM vacancies v LEFT JOIN applications a ON a.vacancy_id = v.id
   GROUP BY v.id ORDER BY v.id;'
```

Сравните ответ с `by_vacancy` из `GET /analytics` для рекрутера.
