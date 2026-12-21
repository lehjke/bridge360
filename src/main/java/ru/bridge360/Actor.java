package ru.bridge360;

record Actor(Role role, Long companyId) {
    boolean isRecruiter() {
        return role == Role.RECRUITER;
    }

    void requireRecruiter() {
        if (!isRecruiter()) {
            throw ApiException.forbidden("Действие доступно рекрутеру");
        }
    }

    void requireCompany() {
        if (isRecruiter()) {
            throw ApiException.forbidden("Действие доступно компании");
        }
    }

    void checkCompany(long ownerId) {
        if (!isRecruiter() && companyId != ownerId) {
            throw ApiException.forbidden("Вакансия принадлежит другой компании");
        }
    }

    enum Role {
        RECRUITER("recruiter"), COMPANY("company");

        private final String value;

        Role(String value) {
            this.value = value;
        }

        String value() {
            return value;
        }
    }
}
