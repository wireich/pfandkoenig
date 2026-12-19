-- Pfandkönig – Bestenliste
-- Einmal komplett im Supabase SQL-Editor ausführen (SQL Editor → New query → einfügen → Run).
-- Kann gefahrlos noch einmal ausgeführt werden.

begin;

-- 1) Tabellen --------------------------------------------------------------

-- Ein Eintrag pro Handy (anonyme Anmeldung). Hält die Gesamtwerte.
create table if not exists public.spieler (
  id              uuid primary key default auth.uid() references auth.users(id) on delete cascade,
  name            text   not null check (char_length(name) between 1 and 24),
  schritte_gesamt bigint not null default 0 check (schritte_gesamt >= 0),
  flaschen_gesamt bigint not null default 0 check (flaschen_gesamt >= 0),
  aktualisiert    timestamptz not null default now()
);

-- Ein Eintrag pro Spieler und Tag. Daraus werden Tag, Woche und Monat berechnet.
create table if not exists public.tage (
  spieler_id uuid not null default auth.uid() references public.spieler(id) on delete cascade,
  tag        date not null,
  schritte   int  not null default 0 check (schritte between 0 and 60000),
  flaschen   int  not null default 0 check (flaschen between 0 and 3000),
  primary key (spieler_id, tag)
);
-- Insgesamt verdientes Geld in Euro, daraus macht das Spiel den Rang (ab V2.7).
-- Leer, solange ein Spieler noch eine ältere Version hat.
alter table public.spieler add column if not exists verdient numeric(12,2) check (verdient >= 0);
create index if not exists tage_tag on public.tage (tag);

-- 2) Plausibilitätsprüfung --------------------------------------------------
-- Werte dürfen nur steigen. Gesamtwerte dürfen pro Upload nur begrenzt springen
-- (zu große Sprünge werden gekappt, nicht abgelehnt – so holt ein Spieler nach
-- langer Pause in ein paar Uploads auf). Tage nur gestern, heute oder morgen.

create or replace function public.pk_pruefen() returns trigger
language plpgsql set search_path = public as $$
declare heute date := (now() at time zone 'Europe/Berlin')::date;
begin
  if tg_table_name = 'spieler' then
    if tg_op = 'UPDATE' then
      new.id := old.id;
      new.schritte_gesamt := least(greatest(new.schritte_gesamt, old.schritte_gesamt), old.schritte_gesamt + 100000);
      new.flaschen_gesamt := least(greatest(new.flaschen_gesamt, old.flaschen_gesamt), old.flaschen_gesamt + 5000);
      -- Der Verdienst darf auch sinken (neues Spiel angefangen), aber nur begrenzt springen
      if old.verdient is not null then
        new.verdient := least(new.verdient, old.verdient + 5000);
      end if;
    end if;
    new.aktualisiert := now();
  else
    if new.tag < heute - 1 or new.tag > heute + 1 then
      raise exception 'Tag % liegt außerhalb des erlaubten Bereichs', new.tag;
    end if;
    if tg_op = 'UPDATE' then
      new.spieler_id := old.spieler_id;
      new.tag        := old.tag;
      new.schritte   := greatest(new.schritte, old.schritte);
      new.flaschen   := greatest(new.flaschen, old.flaschen);
    end if;
  end if;
  return new;
end $$;

drop trigger if exists spieler_pruefen on public.spieler;
create trigger spieler_pruefen before insert or update on public.spieler
  for each row execute function public.pk_pruefen();

drop trigger if exists tage_pruefen on public.tage;
create trigger tage_pruefen before insert or update on public.tage
  for each row execute function public.pk_pruefen();

-- 3) Zugriffsregeln ----------------------------------------------------------
-- Lesen darf jeder. Schreiben nur in den eigenen Eintrag. Löschen niemand.

alter table public.spieler enable row level security;
alter table public.tage    enable row level security;

drop policy if exists "alle lesen"     on public.spieler;
drop policy if exists "selbst anlegen" on public.spieler;
drop policy if exists "selbst ändern"  on public.spieler;
create policy "alle lesen"     on public.spieler for select using (true);
create policy "selbst anlegen" on public.spieler for insert to authenticated with check (id = auth.uid());
create policy "selbst ändern"  on public.spieler for update to authenticated using (id = auth.uid()) with check (id = auth.uid());

drop policy if exists "alle lesen"     on public.tage;
drop policy if exists "selbst anlegen" on public.tage;
drop policy if exists "selbst ändern"  on public.tage;
create policy "alle lesen"     on public.tage for select using (true);
create policy "selbst anlegen" on public.tage for insert to authenticated with check (spieler_id = auth.uid());
create policy "selbst ändern"  on public.tage for update to authenticated using (spieler_id = auth.uid()) with check (spieler_id = auth.uid());

revoke all on public.spieler, public.tage from anon, authenticated;
grant select on public.spieler, public.tage to anon, authenticated;
grant insert, update on public.spieler, public.tage to authenticated;

-- 4) Bestenliste abfragen ------------------------------------------------------
-- wert: 'schritte' | 'flaschen'    zeitraum: 'tag' | 'woche' | 'monat' | 'gesamt'
-- Liefert die Top 20 und zusätzlich den eigenen Platz, falls man nicht dabei ist.

-- Erst löschen, weil sich die Spalten der Antwort geändert haben (es gehen keine Daten verloren)
drop function if exists public.bestenliste(text, text);
create function public.bestenliste(wert text, zeitraum text)
returns table (platz bigint, name text, punkte bigint, ich boolean, verdient numeric)
language sql stable set search_path = public as $$
  with h as (select (now() at time zone 'Europe/Berlin')::date as d),
  von as (
    select case zeitraum
             when 'tag'   then h.d
             when 'woche' then date_trunc('week',  h.d)::date
             when 'monat' then date_trunc('month', h.d)::date
           end as v, h.d as bis
    from h
  ),
  basis as (
    select s.id, s.name, s.verdient,
      case when zeitraum = 'gesamt'
        then case when wert = 'schritte' then s.schritte_gesamt else s.flaschen_gesamt end
        else (select coalesce(sum(case when wert = 'schritte' then t.schritte else t.flaschen end), 0)
              from public.tage t, von
              where t.spieler_id = s.id and t.tag between von.v and von.bis)
      end::bigint as punkte
    from public.spieler s
    where wert in ('schritte', 'flaschen') and zeitraum in ('tag', 'woche', 'monat', 'gesamt')
  ),
  rang as (
    select id, name, verdient, punkte, rank() over (order by punkte desc) as platz
    from basis where punkte > 0
  )
  select platz, name, punkte, id = auth.uid() as ich, verdient
  from rang
  where platz <= 20 or id = auth.uid()
  order by platz, name;
$$;

grant execute on function public.bestenliste(text, text) to anon, authenticated;

-- Dem Spiel sofort die neue Spalte bekannt machen
notify pgrst, 'reload schema';

commit;
