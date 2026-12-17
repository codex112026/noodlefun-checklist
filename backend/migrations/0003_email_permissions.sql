ALTER TABLE authorized_emails ADD COLUMN can_view INTEGER NOT NULL DEFAULT 1;
ALTER TABLE authorized_emails ADD COLUMN can_fill INTEGER NOT NULL DEFAULT 1;
ALTER TABLE authorized_emails ADD COLUMN can_edit INTEGER NOT NULL DEFAULT 1;
ALTER TABLE authorized_emails ADD COLUMN visible_forms TEXT NOT NULL DEFAULT '["kuehl","wareneingang","reinigung","getraenke","schaedlinge","massnahme","notlicht","notlicht_jahr"]';
