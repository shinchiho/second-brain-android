import { serve } from "https://deno.land/std@0.224.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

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

    const { query } = await req.json();
    const cleanQuery = String(query ?? "").trim();
    if (!cleanQuery) {
      return new Response(JSON.stringify({ error: "EMPTY_QUERY" }), { status: 400, headers: corsHeaders });
    }

    // 1. Embed query
    const embRes = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:embedContent?key=${geminiKey}`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          model: "models/text-embedding-004",
          content: { parts: [{ text: cleanQuery }] },
        }),
      },
    );
    const embJson = await embRes.json();
    const queryEmbedding = embJson?.embedding?.values;

    let candidates: Array<Record<string, unknown>> = [];
    if (queryEmbedding) {
      const { data: matches } = await adminClient.rpc("match_memos", {
        query_embedding: queryEmbedding,
        match_count: 8,
        p_user_id: user.id,
      });
      candidates = matches ?? [];
    }

    if (candidates.length === 0) {
      const { data: fallback } = await adminClient
        .from("memos")
        .select("id, raw_text, source_url, title, ai_summary, category, tags, created_at")
        .eq("user_id", user.id)
        .ilike("raw_text", `%${cleanQuery.split(" ")[0]}%`)
        .limit(5);
      candidates = fallback ?? [];
    }

    // 2. Synthesize grounded answer
    const prompt = `사용자의 질문에 대해 아래 저장된 메모만 근거로 한국어로 친절하게 답하세요. 근거가 없으면 모른다고 답하고 지어내지 마세요.
질문: ${cleanQuery}

저장된 메모:
${candidates.map((m, i) => `[${i + 1}] (${m.category}) ${m.title ?? ""} - ${m.ai_summary ?? m.raw_text} | 링크: ${m.source_url ?? "없음"}`).join("\n")}

JSON으로 응답:
{
  "answer": "질문에 대한 답변",
  "matched_ids": ["관련 메모 id 목록"]
}`;

    const gemRes = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${geminiKey}`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          contents: [{ parts: [{ text: prompt }] }],
          generationConfig: { responseMimeType: "application/json", temperature: 0.1 },
        }),
      },
    );

    let answer = "저장된 메모에서 관련 내용을 찾지 못했어요.";
    if (gemRes.ok) {
      const gemJson = await gemRes.json();
      const raw = gemJson?.candidates?.[0]?.content?.parts?.[0]?.text;
      if (raw) {
        try {
          const parsed = JSON.parse(raw);
          answer = parsed.answer ?? answer;
        } catch {
          // ignore
        }
      }
    }

    return new Response(JSON.stringify({ answer, references: candidates }), {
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
