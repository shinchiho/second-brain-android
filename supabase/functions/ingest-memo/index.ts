import { serve } from "https://deno.land/std@0.224.0/http/server.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const CATEGORIES = ["장소", "읽을거리", "쇼핑", "할 일", "아이디어", "문서/정보", "일상", "미분류"] as const;
const FREE_MONTHLY_LIMIT = 30;

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
};

async function fetchOpenGraphFallback(url: string): Promise<{ title?: string; description?: string }> {
  try {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 3500);
    const res = await fetch(url, {
      signal: controller.signal,
      headers: { "User-Agent": "Mozilla/5.0 (compatible; SecondBrainBot/1.0)" },
    });
    clearTimeout(timer);
    if (!res.ok) return {};
    const html = (await res.text()).slice(0, 60000);
    const titleMatch =
      html.match(/<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']/i) ??
      html.match(/<title[^>]*>([^<]+)<\/title>/i);
    const descMatch = html.match(/<meta[^>]+property=["']og:description["'][^>]+content=["']([^"']+)["']/i);
    return {
      title: titleMatch?.[1]?.trim(),
      description: descMatch?.[1]?.trim(),
    };
  } catch {
    return {};
  }
}

async function generateEmbedding(apiKey: string, text: string): Promise<number[] | null> {
  const res = await fetch(
    `https://generativelanguage.googleapis.com/v1beta/models/text-embedding-004:embedContent?key=${apiKey}`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        model: "models/text-embedding-004",
        content: { parts: [{ text: text.slice(0, 4000) }] },
      }),
    },
  );
  if (!res.ok) return null;
  const json = await res.json();
  return json?.embedding?.values ?? null;
}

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

    const body = await req.json();
    const rawText: string = (body.raw_text ?? "").trim();
    const sourceUrl: string | null = body.source_url?.trim() || null;
    const sharedTitle: string | null = body.shared_title?.trim() || null;
    const imageBase64: string | null = body.image_base64 || null;

    if (!rawText && !sourceUrl && !imageBase64) {
      return new Response(JSON.stringify({ error: "EMPTY_INPUT" }), { status: 400, headers: corsHeaders });
    }

    // 1. Check profile & quota
    const { data: profile } = await adminClient
      .from("profiles")
      .select("*")
      .eq("id", user.id)
      .single();

    if (profile) {
      const now = new Date();
      if (new Date(profile.quota_reset_at) <= now) {
        const nextMonth = new Date(now.getFullYear(), now.getMonth() + 1, 1).toISOString();
        await adminClient
          .from("profiles")
          .update({ monthly_quota_used: 0, quota_reset_at: nextMonth })
          .eq("id", user.id);
        profile.monthly_quota_used = 0;
      }
      if (profile.plan === "free" && profile.monthly_quota_used >= FREE_MONTHLY_LIMIT) {
        return new Response(
          JSON.stringify({ error: "QUOTA_EXCEEDED", limit: FREE_MONTHLY_LIMIT }),
          { status: 402, headers: corsHeaders },
        );
      }
    }

    // 2. Duplicate URL merge
    if (sourceUrl) {
      const { data: existing } = await adminClient
        .from("memos")
        .select("id, raw_text")
        .eq("user_id", user.id)
        .eq("source_url", sourceUrl)
        .maybeSingle();

      if (existing) {
        const stamp = new Date().toISOString().slice(0, 10);
        const mergedText = rawText ? `${existing.raw_text}\n\n[추가 메모 ${stamp}] ${rawText}` : existing.raw_text;
        const { data: updated } = await adminClient
          .from("memos")
          .update({ raw_text: mergedText })
          .eq("id", existing.id)
          .select()
          .single();
        return new Response(JSON.stringify({ memo: updated, merged: true }), {
          status: 200,
          headers: { ...corsHeaders, "Content-Type": "application/json" },
        });
      }
    }

    // 3. OG fallback + existing user tags
    const og = sourceUrl ? await fetchOpenGraphFallback(sourceUrl) : {};
    const effectiveTitle = og.title || sharedTitle || null;

    const { data: tagRows } = await adminClient
      .from("tags")
      .select("name")
      .eq("user_id", user.id)
      .order("use_count", { ascending: false })
      .limit(50);
    const existingTags = (tagRows ?? []).map((t) => t.name);

    // 4. Gemini classification & OCR
    const prompt = `당신은 개인 메모를 정리하는 '제2의 두뇌' AI입니다.
아래 입력을 분석해 반드시 JSON으로만 응답하세요.

[고정 대분류 - 아래 8개 중 정확히 1개만 선택]
${CATEGORIES.join(", ")}

[규칙]
1. "4829", "김대리"처럼 맥락이 부족하면 억지로 분류하지 말고 반드시 "미분류"를 선택하세요.
2. 태그는 1~4개(앞에 # 제외)로 뽑되, 기존 사용자 태그 목록에 유사한 태그가 있으면 새 태그를 만들지 말고 기존 태그를 우선 재사용하세요.
3. "금요일까지 예약", "내일 세금 납부" 같은 실행 문장이 있으면 is_todo=true로 설정하고 due_date(YYYY-MM-DD, 오늘 ${new Date().toISOString().slice(0, 10)} 기준)를 추출하세요.
4. 이미지가 있으면 ocr_text에 핵심 글자를 추출하고 ai_summary에 반영하세요.

[기존 사용자 태그]
${existingTags.length > 0 ? existingTags.join(", ") : "(없음)"}

[입력 데이터]
- 원문: ${rawText || "(없음)"}
- URL: ${sourceUrl || "(없음)"}
- 페이지 제목/메타: ${effectiveTitle || "(없음)"} ${og.description ? `| ${og.description}` : ""}

[출력 JSON 스키마]
{
  "title": "짧은 제목 (25자 이내)",
  "ai_summary": "한국어 1~3줄 핵심 요약",
  "category": "8개 고정 대분류 중 하나",
  "tags": ["태그1", "태그2"],
  "is_todo": false,
  "due_date": null,
  "ocr_text": null
}`;

    const parts: unknown[] = [{ text: prompt }];
    if (imageBase64) {
      parts.push({ inlineData: { mimeType: "image/jpeg", data: imageBase64 } });
    }

    const gemRes = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${geminiKey}`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          contents: [{ parts }],
          generationConfig: { responseMimeType: "application/json", temperature: 0.2 },
        }),
      },
    );

    let parsed = {
      title: effectiveTitle || rawText.slice(0, 25) || "새 메모",
      ai_summary: rawText.slice(0, 120),
      category: "미분류",
      tags: [] as string[],
      is_todo: false,
      due_date: null as string | null,
      ocr_text: null as string | null,
    };

    if (gemRes.ok) {
      const gemJson = await gemRes.json();
      const textOut = gemJson?.candidates?.[0]?.content?.parts?.[0]?.text;
      if (textOut) {
        try {
          const obj = JSON.parse(textOut);
          parsed = {
            ...parsed,
            ...obj,
            category: CATEGORIES.includes(obj.category) ? obj.category : "미분류",
            tags: Array.isArray(obj.tags) ? obj.tags.slice(0, 4).map((s: string) => String(s).replace(/^#/, "").trim()).filter(Boolean) : [],
          };
        } catch {
          // fallback to defaults
        }
      }
    }

    // 5. Embedding & related memos
    const embedSource = [parsed.title, parsed.ai_summary, rawText, parsed.ocr_text ?? "", parsed.tags.join(" ")].join("\n");
    const embedding = await generateEmbedding(geminiKey, embedSource);

    let relatedIds: string[] = [];
    if (embedding) {
      const { data: matches } = await adminClient.rpc("match_memos", {
        query_embedding: embedding,
        match_count: 3,
        p_user_id: user.id,
      });
      relatedIds = (matches ?? [])
        .filter((m: { similarity: number }) => m.similarity >= 0.72)
        .map((m: { id: string }) => m.id);
    }

    // 6. Save memo, update tags & quota
    const { data: inserted, error: insertErr } = await adminClient
      .from("memos")
      .insert({
        user_id: user.id,
        raw_text: rawText || effectiveTitle || sourceUrl || "이미지 메모",
        source_url: sourceUrl,
        title: parsed.title,
        ai_summary: parsed.ai_summary,
        category: parsed.category,
        tags: parsed.tags,
        is_todo: Boolean(parsed.is_todo),
        due_date: parsed.due_date || null,
        ocr_text: parsed.ocr_text || null,
        embedding,
        related_memo_ids: relatedIds,
      })
      .select()
      .single();

    if (insertErr) throw insertErr;

    for (const tag of parsed.tags) {
      const { data: existingTag } = await adminClient
        .from("tags")
        .select("id, use_count")
        .eq("user_id", user.id)
        .eq("name", tag)
        .maybeSingle();
      if (existingTag) {
        await adminClient.from("tags").update({ use_count: existingTag.use_count + 1 }).eq("id", existingTag.id);
      } else {
        await adminClient.from("tags").insert({ user_id: user.id, name: tag, use_count: 1 });
      }
    }

    if (profile) {
      await adminClient
        .from("profiles")
        .update({ monthly_quota_used: (profile.monthly_quota_used ?? 0) + 1 })
        .eq("id", user.id);
    }

    return new Response(JSON.stringify({ memo: inserted, merged: false }), {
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
