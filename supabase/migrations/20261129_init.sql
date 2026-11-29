-- Enable pgvector extension for semantic RAG search
create extension if not exists vector;

-- 1. User profiles & subscription quota
create table if not exists public.profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  plan text not null default 'free' check (plan in ('free', 'pro')),
  monthly_quota_used int not null default 0,
  kakao_import_used boolean not null default false,
  quota_reset_at timestamptz not null default (date_trunc('month', now()) + interval '1 month'),
  created_at timestamptz not null default now()
);

alter table public.profiles enable row level security;

create policy "Users can view own profile"
  on public.profiles for select
  using (auth.uid() = id);

create policy "Users can update own profile"
  on public.profiles for update
  using (auth.uid() = id);

-- Auto-create profile on signup
create or replace function public.handle_new_user()
returns trigger
language plpgsql
security definer set search_path = public
as $$
begin
  insert into public.profiles (id) values (new.id)
  on conflict (id) do nothing;
  return new;
end;
$$;

drop trigger if exists on_auth_user_created on auth.users;
create trigger on_auth_user_created
  after insert on auth.users
  for each row execute procedure public.handle_new_user();

-- 2. Memos table (fixed 8 categories)
create table if not exists public.memos (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  raw_text text not null,
  source_url text,
  title text,
  ai_summary text,
  category text not null default '미분류'
    check (category in ('장소', '읽을거리', '쇼핑', '할 일', '아이디어', '문서/정보', '일상', '미분류')),
  tags text[] not null default '{}',
  is_todo boolean not null default false,
  due_date date,
  is_done boolean not null default false,
  image_url text,
  ocr_text text,
  embedding vector(768),
  related_memo_ids uuid[] not null default '{}',
  created_at timestamptz not null default now()
);

create index if not exists idx_memos_user_created on public.memos(user_id, created_at desc);
create index if not exists idx_memos_user_url on public.memos(user_id, source_url) where source_url is not null;
create index if not exists idx_memos_embedding on public.memos using ivfflat (embedding vector_cosine_ops) with (lists = 100);

alter table public.memos enable row level security;

create policy "Users can CRUD own memos"
  on public.memos for all
  using (auth.uid() = user_id)
  with check (auth.uid() = user_id);

-- 3. User tag registry (prevents tag fragmentation)
create table if not exists public.tags (
  id bigserial primary key,
  user_id uuid not null references auth.users(id) on delete cascade,
  name text not null,
  use_count int not null default 1,
  unique(user_id, name)
);

alter table public.tags enable row level security;

create policy "Users can view own tags"
  on public.tags for select
  using (auth.uid() = user_id);

-- 4. Semantic similarity search RPC
create or replace function public.match_memos(
  query_embedding vector(768),
  match_count int default 8,
  p_user_id uuid default auth.uid()
)
returns table (
  id uuid,
  raw_text text,
  source_url text,
  title text,
  ai_summary text,
  category text,
  tags text[],
  created_at timestamptz,
  similarity float
)
language sql
stable
as $$
  select
    m.id,
    m.raw_text,
    m.source_url,
    m.title,
    m.ai_summary,
    m.category,
    m.tags,
    m.created_at,
    1 - (m.embedding <=> query_embedding) as similarity
  from public.memos m
  where m.user_id = p_user_id
    and m.embedding is not null
  order by m.embedding <=> query_embedding
  limit match_count;
$$;
