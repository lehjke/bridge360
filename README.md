# Bridge360

Bridge360 ведёт найм иностранных специалистов от создания вакансии до выхода сотрудника. Рекрутер подбирает кандидатов и передаёт их компании на согласование. После принятия оффера в сервисе можно отслеживать подготовку к переезду и зафиксировать выход на работу.

Java 21, Spring Boot 4.1, Spring Security, Spring JDBC, PostgreSQL 17 и Flyway.

## Локальный запуск

Запустите Docker Compose из корня проекта. API будет доступен на `http://127.0.0.1:8080/api`.

```bash
docker compose up -d --build --wait
curl -fsS -u recruiter:recruiter-local http://127.0.0.1:8080/api/companies
```

| Сотрудник | Логин | Пароль |
| --- | --- | --- |
| Рекрутер | `recruiter` | `recruiter-local` |
| Представитель компании «Север» | `client-a` | `client-a-local` |
| Представитель компании «Восток» | `client-b` | `client-b-local` |

Compose запускает приложение с профилем `local`. При первом запуске Flyway создаёт таблицы и добавляет демонстрационные компании и учётные записи. `docker compose down` останавливает приложение и PostgreSQL. Данные остаются в именованном томе.

Если PostgreSQL запущен отдельно, укажите в IDE переменные `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` и `SPRING_PROFILES_ACTIVE=local`. Затем запустите `ru.bridge360.Bridge360Application`.

Демонстрационные учётные записи создаются только в профиле `local`. Данные компаний хранятся в `companies`, учётные записи с хешами паролей BCrypt — в `accounts`.

## Права доступа

Рекрутер ведёт вакансии и карточки кандидатов для всех компаний. Представитель компании видит свои вакансии и карточки кандидатов, которых рекрутер предложил на эти вакансии. Он может согласовать кандидатуру или отклонить её. Карточка кандидата, история решений и чек-лист остаются доступны компании после закрытия вакансии. Сводка компании учитывает только её вакансии.

## REST API

Запросы к `/api` используют HTTP Basic Auth. Для `POST` и `PUT` передавайте `Content-Type: application/json`. Указывайте зарплату в целых рублях за месяц и дату выхода в формате `YYYY-MM-DD`.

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

При ошибке в данных API возвращает `400`, при неверных или отсутствующих учётных данных — `401`. Код `403` означает, что роль не позволяет выполнить действие, а `404` — что запись не найдена или недоступна компании. Если действие невозможно в текущем статусе, API возвращает `409`. Если формат запроса не поддерживается, API возвращает `415`.

### Подбор

Максимальная оценка — 100 баллов. Совпадение специализации даёт 50 баллов. Перед сравнением сервис приводит текст к одному регистру и убирает лишние пробелы. Если опыт кандидата не меньше требуемого, оценка увеличивается на 30 баллов. Ещё 20 баллов начисляются, если ожидаемая зарплата не выше верхней границы вилки. Ожидания ниже нижней границы тоже подходят.

В `criteria` указано, что было в анкете, с каким требованием это сравнили и сколько баллов начислили за совпадение. Кандидаты с большей оценкой идут первыми. При равной оценке первым идёт меньший ID. Кандидатуру отправляет рекрутер.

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

Вакансия рассчитана на одного сотрудника. Одного и того же кандидата можно представить на неё один раз.

Когда кандидат принимает оффер, рекрутер подтверждает его в сервисе. В той же транзакции создаются четыре пункта чек-листа: документы, готовность к трудоустройству, переезд и дата выхода. Рекрутер может менять отметки до фиксации выхода. Чтобы записать выход, нужно выполнить все четыре пункта и указать дату не позднее текущего дня по Москве.

После выхода вакансия меняет статус с `OPEN` на `FILLED`. Рекрутер закрывает её отдельно, переводя в `CLOSED`. В момент закрытия сервис завершает оставшиеся активные кандидатуры и добавляет записи в их историю.

Во время операций найма сервис блокирует строку вакансии в PostgreSQL. Изменение статуса, запись в историю и связанные изменения проходят в одной транзакции. Связи и уникальность записей контролирует база данных. В сводке видны все текущие статусы, в том числе с нулевым числом записей.

### Сквозной пример

Для примера нужны `curl` и `jq`. При каждом запуске создаются новая вакансия и карточка кандидата. В конце выводятся история кандидатуры и сводка компании «Север».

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

Нужны JDK 21, Maven и запущенный Docker. Testcontainers поднимает отдельный PostgreSQL 17 с теми же миграциями Flyway, что и при обычном запуске. Тесты обращаются к сервису по HTTP. Они проверяют доступ двух компаний, валидацию, подбор, весь путь от согласования до закрытия вакансии и цифры в сводке. Отдельный тест подтверждает, что из двух одновременных запросов на подтверждение разных офферов по одной вакансии проходит только один.
