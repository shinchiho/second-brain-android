import { serve } from "https://deno.land/std@0.224.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const CATEGORIES = ["장소", "읽을거리", "쇼핑", "할 일", "아이디어", "문서/정보", "일상", "미분류"] as const;

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};

serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });

  try {
    const supabaseUrl = Deno.env.get("SUPABASE_URL")!;
    const supabaseAnonKey = Deno.env.get("SUPABASE_ANON_KEY")!;
    const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
    const geminiKey = Deno.env.get("GEMINI_API_KEY")!;

    const authHeader = req.headers.get("Authorization") ?? "";
    const userClient = createClient(supabaseUrl, supabaseAnonKey, {
      global: { headers: { Authorization: authHeader } },
    });
    const adminClient = createClient(supabaseUrl, serviceRoleKey);

    const { data: { user }, error: authErr } = await userClient.auth.getUser();
    if (authErr || !user) {
      return new Response(JSON.stringify({ error: "UNAUTHORIZED" }), { status: 401, headers: corsHeaders });
    }

    const { items } = await req.json();
    if (!Array.isArray(items) || items.length === 0) {
      return new Response(JSON.stringify({ error: "EMPTY_BATCH" }), { status: 400, headers: corsHeaders });
    }

    const { data: profile } = await adminClient.from("profiles").select("*").eq("id", user.id).single();
    if (profile?.plan === "free" && profile.kakao_import_used && items.length > 100) {
      return new Response(JSON.stringify({ error: "PRO_REQUIRED_FOR_FULL_IMPORT" }), { status: 402, headers: corsHeaders });
    }

    const batchItems = items.slice(0, 20);
    const prompt = `아래 카카오톡 '나와의 채팅' 메모 묶음(${batchItems.length}개)을 각각 분류하세요.
고정 카테고리: ${CATEGORIES.join(", ")}
각 항목마다 index, title(25자 이내), ai_summary(1줄 요약), category, tags(1~3개), is_todo(boolean)를 JSON 배열로 반환하세요.

입력 목록:
${batchItems.map((it: { text: string; url?: string }, idx: number) => `${idx}. ${it.text} ${it.url ? `(${it.url})` : ""}`).join("\n")}`;

    const gemRes = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${geminiKey}`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          contents: [{ parts: [{ text: prompt }] }],
          generationConfig: { responseMimeType: "application/json", temperature: 0.2 },
        }),
      },
    );

    let classified: Array<{ index: number; title?: string; ai_summary?: string; category?: string; tags?: string[]; is_todo?: boolean }> = [];
    if (gemRes.ok) {
      const gemJson = await gemRes.json();
      const raw = gemJson?.candidates?.[0]?.content?.parts?.[0]?.text;
      if (raw) {
        try {
          classified = JSON.parse(raw);
        } catch {
          classified = [];
        }
      }
    }

    const rowsToInsert = batchItems.map((it: { text: string; url?: string; createdAt?: string }, idx: number) => {
      const c = classified.find((x) => x.index === idx);
      const category = c?.category && (CATEGORIES as readonly string[]).includes(c.category) ? c.category : "미분류";
      return {
        user_id: user.id,
        raw_text: it.text,
        source_url: it.url ?? null,
        title: c?.title ?? it.text.slice(0, 25),
        ai_summary: c?.ai_summary ?? it.text.slice(0, 100),
        category,
        tags: Array.isArray(c?.tags) ? c.tags.slice(0, 3) : [],
        is_todo: Boolean(c?.is_todo),
        created_at: it.createdAt ?? new Date().toISOString(),
      };
    });

    const { data: inserted, error: insertErr } = await adminClient.from("memos").insert(rowsToInsert).select("id");
    if (insertErr) throw insertErr;

    await adminClient.from("profiles").update({ kakao_import_used: true }).eq("id", user.id);

    return new Response(JSON.stringify({ imported: inserted?.length ?? 0 }), {
      status: 200,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  } catch (err) {
    return new Response(JSON.stringify({ error: String(err) }), {
      status: 500,
      headers: { ...corsHeaders, "Content-Type": "application/json" },
    });
  }
});
