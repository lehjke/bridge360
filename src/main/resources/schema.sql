CREATE TABLE IF NOT EXISTS companies (
    id BIGINT PRIMARY KEY,
    name VARCHAR(150) UNIQUE NOT NULL
);

CREATE TABLE IF NOT EXISTS vacancies (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES companies(id),
    title VARCHAR(150) NOT NULL,
    specialization VARCHAR(120) NOT NULL,
    min_experience_years INTEGER NOT NULL CHECK (min_experience_years >= 0),
    salary_budget_max INTEGER NOT NULL CHECK (salary_budget_max > 0),
    status VARCHAR(16) NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'closed'))
);

CREATE INDEX IF NOT EXISTS vacancies_company_idx ON vacancies(company_id, id);

CREATE TABLE IF NOT EXISTS candidates (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(150) NOT NULL,
    specialization VARCHAR(120) NOT NULL,
    experience_years INTEGER NOT NULL CHECK (experience_years >= 0),
    salary_expectation INTEGER NOT NULL CHECK (salary_expectation > 0)
);

CREATE TABLE IF NOT EXISTS applications (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    vacancy_id BIGINT NOT NULL REFERENCES vacancies(id),
    candidate_id BIGINT NOT NULL REFERENCES candidates(id),
    status VARCHAR(16) NOT NULL DEFAULT 'proposed'
        CHECK (status IN ('proposed', 'accepted', 'rejected', 'offer_confirmed', 'started')),
    UNIQUE (vacancy_id, candidate_id)
);

CREATE INDEX IF NOT EXISTS applications_candidate_idx ON applications(candidate_id, vacancy_id);

CREATE TABLE IF NOT EXISTS application_history (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    application_id BIGINT NOT NULL REFERENCES applications(id),
    from_status VARCHAR(16),
    to_status VARCHAR(16) NOT NULL
        CHECK (to_status IN ('proposed', 'accepted', 'rejected', 'offer_confirmed', 'started')),
    role VARCHAR(16) NOT NULL CHECK (role IN ('recruiter', 'company')),
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    reason VARCHAR(1000),
    CHECK ((from_status IS NULL) = (to_status = 'proposed')),
    CHECK ((reason IS NOT NULL) = (to_status = 'rejected'))
);

CREATE INDEX IF NOT EXISTS history_application_idx ON application_history(application_id, id);

CREATE TABLE IF NOT EXISTS relocation_items (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    application_id BIGINT NOT NULL REFERENCES applications(id),
    item_name VARCHAR(150) NOT NULL,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (application_id, item_name)
);

INSERT INTO companies(id, name) VALUES (1, 'Альфа'), (2, 'Бета')
ON CONFLICT (id) DO NOTHING;
