CREATE TABLE companies (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(150) UNIQUE NOT NULL
);

CREATE TABLE accounts (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username VARCHAR(80) UNIQUE NOT NULL,
    password_hash VARCHAR(60) NOT NULL,
    role VARCHAR(16) NOT NULL,
    company_id BIGINT REFERENCES companies(id),
    CHECK ((role = 'RECRUITER' AND company_id IS NULL) OR
           (role = 'CLIENT' AND company_id IS NOT NULL))
);

CREATE TABLE vacancies (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES companies(id),
    title VARCHAR(150) NOT NULL,
    specialization VARCHAR(120) NOT NULL,
    min_experience_months INTEGER NOT NULL CHECK (min_experience_months >= 0),
    salary_min_rub INTEGER NOT NULL CHECK (salary_min_rub > 0),
    salary_max_rub INTEGER NOT NULL CHECK (salary_max_rub >= salary_min_rub),
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'FILLED', 'CLOSED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_at TIMESTAMPTZ,
    CHECK ((status = 'CLOSED') = (closed_at IS NOT NULL))
);

CREATE INDEX vacancies_company_idx ON vacancies(company_id, id);

CREATE TABLE candidates (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    full_name VARCHAR(150) NOT NULL,
    specialization VARCHAR(120) NOT NULL,
    experience_months INTEGER NOT NULL CHECK (experience_months >= 0),
    salary_expectation_rub INTEGER NOT NULL CHECK (salary_expectation_rub > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE applications (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    vacancy_id BIGINT NOT NULL REFERENCES vacancies(id),
    candidate_id BIGINT NOT NULL REFERENCES candidates(id),
    status VARCHAR(24) NOT NULL DEFAULT 'SUBMITTED' CHECK (status IN (
        'SUBMITTED', 'APPROVED', 'REJECTED', 'OFFER_SENT', 'OFFER_CONFIRMED',
        'WORK_STARTED', 'WITHDRAWN', 'VACANCY_CLOSED'
    )),
    work_started_on DATE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (vacancy_id, candidate_id),
    CHECK ((status = 'WORK_STARTED') = (work_started_on IS NOT NULL))
);

CREATE INDEX applications_candidate_idx ON applications(candidate_id, vacancy_id);

CREATE UNIQUE INDEX one_confirmed_hire_per_vacancy ON applications(vacancy_id)
    WHERE status IN ('OFFER_CONFIRMED', 'WORK_STARTED');

CREATE TABLE application_history (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    application_id BIGINT NOT NULL REFERENCES applications(id),
    action VARCHAR(24) NOT NULL,
    from_status VARCHAR(24),
    to_status VARCHAR(24) NOT NULL,
    actor_id BIGINT NOT NULL REFERENCES accounts(id),
    comment VARCHAR(1000),
    decided_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX application_history_application_idx ON application_history(application_id, id);

CREATE TABLE relocation_items (
    application_id BIGINT NOT NULL REFERENCES applications(id),
    code VARCHAR(32) NOT NULL,
    label VARCHAR(150) NOT NULL,
    position SMALLINT NOT NULL CHECK (position > 0),
    completed_at TIMESTAMPTZ,
    completed_by BIGINT REFERENCES accounts(id),
    PRIMARY KEY (application_id, code),
    UNIQUE (application_id, position),
    CHECK ((completed_at IS NULL) = (completed_by IS NULL))
);
