# Bridge360

REST API для сопровождения найма иностранных специалистов. Рекрутер создаёт вакансии и карточки кандидатов, сравнивает анкеты с требованиями и отправляет кандидатуры на согласование. Компания принимает решение по своим вакансиям. После принятия оффера рекрутер ведёт чек-лист релокации, фиксирует выход сотрудника и закрывает вакансию.

Java 21, Spring Boot 4.1, Spring Security, Spring JDBC, PostgreSQL 17 и Flyway.

## Локальный запуск

Из корня проекта запустите Docker Compose. Доступ к API открывается на `http://127.0.0.1:8080/api`.

```bash
docker compose up -d --build --wait
curl -fsS -u recruiter:recruiter-local http://127.0.0.1:8080/api/companies
```

| Сотрудник | Логин | Пароль |
| --- | --- | --- |
| Рекрутер | `recruiter` | `recruiter-local` |
| Представитель компании «Север» | `client-a` | `client-a-local` |
| Представитель компании «Восток» | `client-b` | `client-b-local` |

Compose включает профиль `local` с демонстрационными компаниями и учётными записями. Flyway создаёт структуру БД при первом запуске. `docker compose down` останавливает сервис и PostgreSQL. Именованный том сохраняет данные для следующего запуска.

Для запуска приложения из IDE с отдельной базой укажите `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` и `SPRING_PROFILES_ACTIVE=local`. Точка входа — `ru.bridge360.Bridge360Application`. Вне профиля `local` демонстрационные учётные записи не создаются. Компании и учётные записи хранятся в таблицах `companies` и `accounts`, пароли хранятся в виде хешей BCrypt.

## Права доступа

Рекрутер работает со всеми компаниями, ведёт вакансии и карточки кандидатов, отправляет кандидатуры на согласование и сопровождает найм. Компания видит собственные вакансии, кандидатов, представленных на эти вакансии, и относящиеся к ним решения, чек-листы и сводку. Доступ к каталогу кандидатов открывается компании по факту представления конкретного кандидата и сохраняется для просмотра истории после завершения подбора. Решение о согласовании или отказе принимает компания.

## REST API

Все пути ниже начинаются с `/api`. Используйте HTTP Basic Auth. Для `POST` и `PUT` передавайте `Content-Type: application/json`. Даты выхода передаются как `YYYY-MM-DD`. Денежные суммы — целые рубли за месяц.

| Метод и путь | Доступ | Запрос или результат |
| --- | --- | --- |
| `GET /companies` | Рекрутер, компания | Список доступных компаний с `id` и `name` |
| `POST /vacancies` | Рекрутер | `companyId`, `title`, `specialization`, `minExperienceMonths`, `salaryMinRub`, `salaryMaxRub`. Возвращает карточку и `201` |
| `GET /vacancies`, `GET /vacancies/{id}` | Рекрутер, компания | Список или карточка вакансии со статусом и датами |
| `POST /candidates` | Рекрутер | `fullName`, `specialization`, `experienceMonths`, `salaryExpectationRub`. Возвращает карточку и `201` |
| `GET /candidates`, `GET /candidates/{id}` | Рекрутер, компания | Список или карточка доступного кандидата |
| `GET /vacancies/{id}/matches` | Рекрутер | Ранжированный список с `candidateId`, `fullName`, `score` и `criteria` |
| `POST /vacancies/{id}/applications` | Рекрутер | `candidateId` и необязательный `comment`. Возвращает кандидатуру и `201` |
| `GET /vacancies/{id}/applications`, `GET /applications/{id}` | Рекрутер, компания | Список или карточка кандидатуры со статусом и `workStartedOn` |
| `POST /applications/{id}/decisions` | По типу решения | `action`, необязательный `comment`, `workStartedOn` только для `START_WORK`. Возвращает обновлённую кандидатуру |
| `GET /applications/{id}/history` | Рекрутер, компания | Действия по порядку с предыдущим и новым статусами, автором, комментарием и временем |
| `GET /applications/{id}/relocation-items` | Рекрутер, компания | Пункты с кодом, названием, позицией, автором и временем выполнения |
| `PUT /applications/{id}/relocation-items/{code}` | Рекрутер | `{"completed": true}` отмечает пункт, `{"completed": false}` снимает отметку. Возвращает пункт |
| `POST /vacancies/{id}/close` | Рекрутер | Пустой объект `{}`. Возвращает `204` |
| `GET /analytics` | Рекрутер, компания | `vacanciesByStatus`, `applicationsByStatus` и `byVacancy` с разбивкой по каждой доступной вакансии |

API возвращает `400` при некорректном вводе, `401` при отсутствии действительных учётных данных, `403` для недоступного роли действия, `404` для отсутствующего или скрытого объекта, `409` при конфликте с текущим состоянием, `415` при неподдерживаемом типе тела.

### Подбор

За совпадение специализации начисляется 50 баллов. При сравнении игнорируются регистр и повторяющиеся пробелы. Опыт не ниже требуемого даёт 30 баллов. Зарплатные ожидания в пределах верхнего бюджета дают 20 баллов, включая ожидания ниже нижней границы вилки. Ответ содержит фактическое значение, требование, результат, начисленные баллы и объяснение по каждому критерию. Список сортируется по убыванию оценки, при равенстве — по возрастанию ID кандидата. Итоговый балл помогает рекрутеру оценить анкету, а отправку кандидатуры он выполняет сам.

### Переходы

| Действие | Кто выполняет | Исходный статус | Новый статус |
| --- | --- | --- | --- |
| Представление кандидатуры | Рекрутер | — | `SUBMITTED` |
| `APPROVE` | Компания | `SUBMITTED` | `APPROVED` |
| `REJECT` | Компания | `SUBMITTED` | `REJECTED` |
| `SEND_OFFER` | Рекрутер | `APPROVED` | `OFFER_SENT` |
| `CONFIRM_OFFER` | Рекрутер | `OFFER_SENT` | `OFFER_CONFIRMED` |
| `START_WORK` | Рекрутер | `OFFER_CONFIRMED` | `WORK_STARTED` |
| `WITHDRAW` | Рекрутер | `SUBMITTED`, `APPROVED`, `OFFER_SENT` или `OFFER_CONFIRMED` | `WITHDRAWN` |
| Закрытие вакансии | Рекрутер | `SUBMITTED`, `APPROVED` или `OFFER_SENT` | `VACANCY_CLOSED` |

На вакансию предусмотрена одна позиция. Кандидата можно представить на одну и ту же вакансию один раз. После принятия оффера кандидатом рекрутер фиксирует подтверждение. Сервис в той же транзакции создаёт пункты по готовности документов, трудоустройству, переезду и дате выхода. До фиксации выхода рекрутер может менять отметки. Для выхода нужно выполнить весь чек-лист и указать дату не позднее текущего дня по Москве. Вакансия переходит из `OPEN` в `FILLED`, затем рекрутер переводит её в `CLOSED`. При закрытии оставшиеся активные кандидатуры завершаются с записью в истории.

Связи и уникальные ограничения хранятся в PostgreSQL. Для операций найма сервис блокирует строку вакансии и в одной транзакции записывает новый статус, историю и связанные изменения. Сводка считается по текущим статусам и включает нулевые значения.

### Сквозной пример

Запустите из терминала с `curl` и `jq`. Команды создают пробную вакансию и кандидата. Повторный запуск создаёт новую пару записей.

```bash
set -euo pipefail
base=http://127.0.0.1:8080/api
recruiter=recruiter:recruiter-local
client=client-a:client-a-local

write() {
  local method=$1 credentials=$2 path=$3 body=$4
  curl -fsS -u "$credentials" -X "$method" -H 'Content-Type: application/json' -d "$body" "$base$path"
}

company=$(curl -fsS -u "$client" "$base/companies" | jq -er '.[0].id')
vacancy=$(write POST "$recruiter" /vacancies "$(jq -nc --argjson company "$company" \
  '{companyId:$company,title:"Java-разработчик",specialization:"Java Backend",
    minExperienceMonths:24,salaryMinRub:150000,salaryMaxRub:200000}')" | jq -er '.id')
candidate=$(write POST "$recruiter" /candidates \
  '{"fullName":"Алекс Ким","specialization":"Java Backend","experienceMonths":36,"salaryExpectationRub":180000}' | jq -er '.id')
curl -fsS -u "$recruiter" "$base/vacancies/$vacancy/matches" | jq .
application=$(write POST "$recruiter" "/vacancies/$vacancy/applications" \
  "$(jq -nc --argjson candidate "$candidate" '{candidateId:$candidate}')" | jq -er '.id')
path=/applications/$application

write POST "$client" "$path/decisions" '{"action":"APPROVE","comment":"Согласовано"}' | jq .
write POST "$recruiter" "$path/decisions" '{"action":"SEND_OFFER"}' | jq .
write POST "$recruiter" "$path/decisions" '{"action":"CONFIRM_OFFER"}' | jq .

codes=$(curl -fsS -u "$recruiter" "$base$path/relocation-items" | jq -er '.[].code')
while IFS= read -r code; do
  write PUT "$recruiter" "$path/relocation-items/$code" '{"completed":true}' | jq .
done <<< "$codes"

today=$(TZ=Europe/Moscow date +%F)
write POST "$recruiter" "$path/decisions" \
  "$(jq -nc --arg today "$today" '{action:"START_WORK",workStartedOn:$today}')" | jq .
write POST "$recruiter" "/vacancies/$vacancy/close" '{}'

curl -fsS -u "$client" "$base$path/history" | jq .
curl -fsS -u "$client" "$base/analytics" | jq .
```

## Тесты

```bash
mvn verify
```

Нужны JDK 21, Maven и запущенный Docker. Testcontainers поднимает отдельный PostgreSQL 17, Flyway применяет те же миграции, что и при локальном запуске. Интеграционные тесты обращаются к API по HTTP и покрывают авторизацию, изоляцию двух компаний, ранжирование, валидацию, полный цикл найма, аналитику и конкурентное подтверждение двух офферов на одну вакансию.
