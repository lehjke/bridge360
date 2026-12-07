INSERT INTO companies (name) VALUES ('Север'), ('Восток')
ON CONFLICT (name) DO NOTHING;

INSERT INTO accounts (username, password_hash, role, company_id) VALUES
    ('recruiter', '$2y$10$9jLkhvqvGpeCG6EGi9o.5eB35M0f748Hmvl411epaWTUhpMDq58XW', 'RECRUITER', NULL),
    ('client-a', '$2y$10$98wWHX.OaVI7zit.htBWmOIo1pfaHjwOvM5gSjb7/8jNgQwtLE2re', 'CLIENT', (SELECT id FROM companies WHERE name = 'Север')),
    ('client-b', '$2y$10$q39ixrl7XNeuudc6dfcBhuevCfkViPxnboy4zxVuUXQ4nApb2HmKa', 'CLIENT', (SELECT id FROM companies WHERE name = 'Восток'))
ON CONFLICT (username) DO NOTHING;
