#!/usr/bin/env bash
set -euo pipefail

api_url="${API_URL:-http://127.0.0.1:8080/api}"

request() {
  local method="$1"
  local path="$2"
  local role="$3"
  local company_id="$4"
  local body="$5"
  local expected_status="$6"
  local response status response_body
  local -a arguments

  arguments=(-sS -X "$method" -H "X-Role: $role")
  if [[ -n "$company_id" ]]; then
    arguments+=(-H "X-Company-Id: $company_id")
  fi
  if [[ -n "$body" ]]; then
    arguments+=(-H 'Content-Type: application/json' --data "$body")
  fi

  response=$(curl "${arguments[@]}" -w $'\n%{http_code}' "$api_url$path")
  status="${response##*$'\n'}"
  response_body="${response%$'\n'*}"

  if [[ "$status" != "$expected_status" ]]; then
    printf 'Ожидался HTTP %s, получен %s для %s %s\n%s\n' \
      "$expected_status" "$status" "$method" "$path" "$response_body" >&2
    return 1
  fi

  printf '%s' "$response_body"
}

company_alpha=1
company_beta=2
request GET /companies company "$company_alpha" "" 200 |
  jq -e 'length == 1 and .[0].name == "Альфа"' >/dev/null
request GET /companies company "$company_beta" "" 200 |
  jq -e 'length == 1 and .[0].name == "Бета"' >/dev/null

vacancy_java=$(request POST /vacancies company "$company_alpha" \
  '{"title":"Java-разработчик","specialization":"Java","min_experience_years":3,"salary_budget_max":200000}' 201 |
  jq -er '.vacancy_id')
vacancy_qa=$(request POST /vacancies company "$company_beta" \
  '{"title":"QA-инженер","specialization":"QA","min_experience_years":2,"salary_budget_max":150000}' 201 |
  jq -er '.vacancy_id')

candidate_ivan=$(request POST /candidates recruiter "" \
  '{"name":"Иван","specialization":"Java","experience_years":4,"salary_expectation":180000}' 201 |
  jq -er '.candidate_id')
candidate_anna=$(request POST /candidates recruiter "" \
  '{"name":"Анна","specialization":"Java","experience_years":1,"salary_expectation":190000}' 201 |
  jq -er '.candidate_id')
candidate_oleg=$(request POST /candidates recruiter "" \
  '{"name":"Олег","specialization":"QA","experience_years":1,"salary_expectation":230000}' 201 |
  jq -er '.candidate_id')
candidate_ids=$(jq -nc --argjson ivan "$candidate_ivan" --argjson anna "$candidate_anna" \
  --argjson oleg "$candidate_oleg" '[$ivan,$anna,$oleg]')

printf 'Оценки для вакансии Java: '
request GET "/vacancies/$vacancy_java/matches" recruiter "" "" 200 |
  jq -e --argjson ids "$candidate_ids" \
    '[.[] | select(.candidate_id as $id | $ids | index($id) != null)]
     | all(.[]; (.criteria | length == 3 and all(.[]; .explanation != "")))
       and map([.candidate_id,.score]) == [[$ids[0],3],[$ids[1],2],[$ids[2],0]]' >/dev/null
printf '[3, 2, 0]\n'

printf 'Оценки для вакансии QA: '
request GET "/vacancies/$vacancy_qa/matches" recruiter "" "" 200 |
  jq -e --argjson ids "$candidate_ids" \
    '[.[] | select(.candidate_id as $id | $ids | index($id) != null)]
     | all(.[]; (.criteria | length == 3 and all(.[]; .explanation != "")))
       and map([.candidate_id,.score]) == [[$ids[0],1],[$ids[2],1],[$ids[1],0]]' >/dev/null
printf '[1, 1, 0]\n'

request GET "/vacancies/$vacancy_java" company "$company_beta" "" 403 >/dev/null
printf 'Компания Бета не видит вакансию Альфы: HTTP 403\n'

application_ivan=$(request POST "/vacancies/$vacancy_java/applications" recruiter "" \
  "$(jq -nc --argjson id "$candidate_ivan" '{candidate_id:$id}')" 201 |
  jq -er '.application_id')
application_anna=$(request POST "/vacancies/$vacancy_java/applications" recruiter "" \
  "$(jq -nc --argjson id "$candidate_anna" '{candidate_id:$id}')" 201 |
  jq -er '.application_id')
application_oleg=$(request POST "/vacancies/$vacancy_java/applications" recruiter "" \
  "$(jq -nc --argjson id "$candidate_oleg" '{candidate_id:$id}')" 201 |
  jq -er '.application_id')

printf 'Предложения по вакансии Java видны компании Альфа: '
request GET "/vacancies/$vacancy_java/applications" company "$company_alpha" "" 200 |
  jq -e --argjson ivan "$candidate_ivan" --argjson anna "$candidate_anna" \
    --argjson oleg "$candidate_oleg" \
    '([.[].candidate_id] | sort) == ([$ivan,$anna,$oleg] | sort)' >/dev/null
printf 'OK\n'

request POST "/applications/$application_ivan/decisions" company "$company_alpha" \
  '{"action":"confirm_offer"}' 409 >/dev/null
printf 'Подтверждение офера до решения компании отклонено: HTTP 409\n'

request POST "/applications/$application_anna/decisions" company "$company_alpha" \
  '{"action":"reject","reason":"Нет подходящего графика"}' 200 | jq -e '.status == "rejected"' >/dev/null
request POST "/applications/$application_ivan/decisions" company "$company_alpha" \
  '{"action":"accept"}' 200 | jq -e '.status == "accepted"' >/dev/null
request POST "/applications/$application_ivan/decisions" company "$company_alpha" \
  '{"action":"confirm_offer"}' 200 | jq -e '.status == "offer_confirmed"' >/dev/null

item_id=$(request GET "/applications/$application_ivan/relocation-items" recruiter "" "" 200 |
  jq -er '.[0].item_id')
request PUT "/applications/$application_ivan/relocation-items/$item_id" recruiter "" \
  '{"completed":true}' 200 | jq -e '.completed == true' >/dev/null
request POST "/applications/$application_ivan/decisions" recruiter "" \
  '{"action":"start"}' 200 | jq -e '.status == "started"' >/dev/null

request POST "/vacancies/$vacancy_java/close" recruiter "" "" 200 |
  jq -e '.status == "closed"' >/dev/null
request POST "/vacancies/$vacancy_java/applications" recruiter "" \
  "$(jq -nc --argjson id "$candidate_ivan" '{candidate_id:$id}')" 409 >/dev/null
request PUT "/applications/$application_ivan/relocation-items/$item_id" recruiter "" \
  '{"completed":true}' 200 | jq -e '.completed == true' >/dev/null

request GET "/applications/$application_oleg" company "$company_alpha" "" 200 |
  jq -e '.status == "proposed"' >/dev/null
request GET "/applications/$application_anna/history" company "$company_alpha" "" 200 |
  jq -e 'any(.[]; .reason == "Нет подходящего графика" and .to_status == "rejected")' >/dev/null
request GET /analytics company "$company_alpha" "" 200 |
  jq -e '.vacancies_by_status.closed >= 1 and .applications_by_status.started >= 1' >/dev/null

printf 'Сценарий завершён. Вакансия %s закрыта, кандидатура %s получила статус started.\n' \
  "$vacancy_java" "$application_ivan"
printf 'Кандидатура %s осталась proposed после закрытия вакансии.\n' "$application_oleg"
