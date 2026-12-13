//! Stage 2 Unicode work shared by the Java text helpers.
//!
//! The public surface of this module is deliberately JNI-only.  Java owns the
//! text objects, spans, drawables, and the fallback path; Rust only receives a
//! UTF-16 snapshot and returns UTF-16 ranges or a UTF-16 transliteration.

use jni::objects::{JCharArray, JClass};
use jni::sys::{jcharArray, jint, jintArray};
use jni::JNIEnv;
use std::collections::HashMap;
use std::ptr;
use std::sync::OnceLock;

const RU_TRANSLIT_DATA: &str = r#"0430=a;0431=b;0432=v;0433=g;0434=d;0435=e;0451=yo;0436=zh;0437=z;0438=i;0439=i;043A=k;043B=l;043C=m;043D=n;043E=o;043F=p;0440=r;0441=s;0442=t;0443=u;0444=f;0445=h;0446=ts;0447=ch;0448=sh;0449=sch;044B=i;044C=;044A=;044D=e;044E=yu;044F=ya"#;

// This is LocaleController.translitChars from the checked-in Java source.
// The one two-code-unit Java key (i + U+0307) is handled explicitly below,
// because the Java loop otherwise visits one UTF-16 code unit at a time.
const TRANSLIT_DATA: &str = r#"023C=c;1D87=n;0256=d;1EFF=y;1D13=o;00F8=o;1E01=a;02AF=h;0177=y;029E=k;1EEB=u;A733=aa;0133=ij;1E3D=l;026A=i;1E07=b;0280=r;011B=e;FB03=ffi;01A1=o;2C79=r;1ED3=o;01D0=i;A755=p;00FD=y;1E1D=e;2092=o;2C65=a;0299=b;1E1B=e;0188=c;0266=h;1D6C=b;1E63=s;0111=d;1ED7=o;025F=j;1E9A=a;024F=y;028C=v;A753=p;FB01=fi;1D84=k;1E0F=d;1D0C=l;0117=e;1D0B=k;010B=c;0281=r;0195=hv;0180=b;1E4D=o;0223=ou;01F0=j;1D83=g;0249=j;01E7=g;01F9=n;01E7=g;01F3=dz;017A=z;A737=au;01D6=u;1D79=g;022F=o;0250=a;0105=a;00F5=o;027B=r;A74D=o;01DF=a;0234=l;0282=s;FB02=fl;0209=i;2C7B=e;1E49=n;00EF=i;00F1=n;1D09=i;0287=t;1E93=z;1EF7=y;0233=y;1E69=s;027D=r;011D=g;1D1D=u;1E33=k;A76B=et;012B=i;0165=t;A73F=c;029F=l;A739=av;00FB=u;00E6=ae;0103=a;01D8=u;A785=s;1D63=r;1D00=a;0183=b;1E29=h;1E67=s;2091=e;029C=h;1E8B=x;A745=k;1E0B=d;01A3=oi;A751=p;0127=h;2C74=v;1E87=w;01F9=n;026F=m;0261=g;0274=n;1D18=p;1D65=v;016B=u;1E03=b;1E57=p;00E5=a;0255=c;1ECD=o;1EAF=a;0192=f;01E3=ae;A761=vy;FB00=ff;1D89=r;00F4=o;01FF=o;1E73=u;0225=z;1E1F=f;1E13=d;0207=e;0215=u;0235=n;02A0=q;1EA5=a;01E9=k;0129=i;1E75=u;0167=t;027E=r;0199=k;1E6B=t;A757=q;1EAD=a;0284=j;019A=l;1D82=f;1D74=s;A783=r;1D8C=v;0275=o;1E09=c;1D64=u;1E91=z;1E79=u;0148=n;028D=w;1EA7=a;01C9=lj;0253=b;027C=r;00F2=o;1E98=w;0257=d;A73D=ay;01B0=u;1D80=b;01DC=u;1EB9=e;01E1=a;0265=h;1E4F=o;01D4=u;028E=y;0231=o;1EC7=e;1EBF=e;012D=i;2C78=e;1E6F=t;1D91=d;1E27=h;1E65=s;00EB=e;1D0D=m;00F6=o;00E9=e;0131=i;010F=d;1D6F=m;1EF5=y;0175=w;1EC1=e;1EE9=u;01B6=z;0135=j;1E0D=d;016D=u;029D=j;00EA=e;01DA=u;0121=g;1E59=r;019E=n;1E17=e;1E9D=s;1D81=d;0137=k;1D02=ae;0258=e;1EE3=o;1E3F=m;A730=f;1EB5=a;A74F=oo;1D86=m;1D7D=p;1EEF=u;2C6A=k;1E25=h;0163=t;1D71=p;1E41=m;00E1=a;1D0E=n;A75F=v;00E8=e;1D8E=z;A77A=d;1D88=p;026B=l;1D22=z;0271=m;1E5D=r;1E7D=v;0169=u;00DF=ss;0125=h;1D75=t;0290=z;1E5F=r;0272=n;00E0=a;1E99=y;1EF3=y;1D14=oe;2093=x;0217=u;2C7C=j;1EAB=a;0291=z;1E9B=s;1E2D=i;A735=ao;0240=z;00FF=y;01DD=e;01ED=o;1D05=d;1D85=l;00F9=u;1EA1=a;1E05=b;1EE5=u;1EB1=a;1D1B=t;01B4=y;2C66=t;2C61=l;0237=j;1D76=z;1E2B=h;2C73=w;1E35=k;1EDD=o;00EE=i;0123=g;0205=e;0227=a;1EB3=a;024B=q;1E6D=t;A778=um;1D04=c;1E8D=x;1EE7=u;1EC9=i;1D1A=r;015B=s;A74B=o;1EF9=y;1E61=s;01CC=nj;0201=a;1E97=t;013A=l;017E=z;1D7A=th;018C=d;0219=s;0161=s;1D99=u;1EBD=e;1E9C=s;0247=e;1E77=u;1ED1=o;023F=s;1D20=v;A76D=is;1D0F=o;025B=e;01FB=a;FB04=ffl;2C7A=o;020B=i;1D6B=ue;0221=d;2C6C=z;1E81=w;1D8F=a;A787=t;011F=g;0273=n;029B=g;1D1C=u;1EA9=a;1E45=n;0268=i;1D19=r;01CE=a;017F=s;022B=o;027F=r;01AD=t;1E2F=i;01FD=ae;2C71=v;0276=oe;1E43=m;017C=z;0115=e;A73B=av;1EDF=o;1EC5=e;026C=l;1ECB=i;1D6D=d;FB06=st;1E37=l;0155=r;1D15=ou;0288=t;0101=a;1E19=e;1D11=o;00E7=c;1D8A=s;1EB7=a;0173=u;1EA3=a;01E5=g;A741=k;1E95=z;015D=s;1E15=e;0260=g;A749=l;A77C=f;1D8D=x;01D2=o;0119=e;1ED5=o;01AB=t;01EB=o;1E47=n;0107=c;1D77=g;1E85=w;1E11=d;1E39=l;0153=oe;1D73=r;013C=l;0211=r;022D=o;1D70=n;1D01=ae;0140=l;00E4=a;01A5=p;1ECF=o;012F=i;0213=r;01C6=dz;1E21=g;1E7B=u;014D=o;013E=l;1E83=w;021B=t;0144=n;024D=r;0203=a;00FC=u;A781=l;1D10=o;1EDB=o;1D03=b;0279=r;1D72=r;028F=y;1D6E=f;2C68=h;014F=o;00FA=u;1E5B=r;02AE=h;00F3=o;016F=u;1EE1=o;1E55=p;1D96=i;1EF1=u;00E3=a;1D62=i;1E71=t;1EC3=e;1EED=u;00ED=i;0254=o;027A=r;0262=g;0159=r;1E96=h;0171=u;020D=o;1E3B=l;1E23=h;0236=t;0146=n;1D92=e;00EC=i;1E89=w;0113=e;1D07=e;0142=l;1ED9=o;026D=l;1E8F=y;1D0A=j;1E31=k;1E7F=v;0229=e;00E2=a;015F=s;0157=r;028B=v;2090=a;2184=c;1D93=e;0270=m;1D21=w;020F=o;010D=c;01F5=g;0109=c;1D97=o;A743=k;A759=q;1E51=o;A731=s;1E53=o;021F=h;0151=o;A729=tz;1EBB=e;0456=i;0457=i"#;

const MARK_RANGES_DATA: &str = r#"300-36F;483-489;591-5BD;5BF-5BF;5C1-5C2;5C4-5C5;5C7-5C7;610-61A;64B-65F;670-670;6D6-6DC;6DF-6E4;6E7-6E8;6EA-6ED;711-711;730-74A;7A6-7B0;7EB-7F3;7FD-7FD;816-819;81B-823;825-827;829-82D;859-85B;898-89F;8CA-8E1;8E3-902;93A-93A;93C-93C;941-948;94D-94D;951-957;962-963;981-981;9BC-9BC;9C1-9C4;9CD-9CD;9E2-9E3;9FE-9FE;A01-A02;A3C-A3C;A41-A42;A47-A48;A4B-A4D;A51-A51;A70-A71;A75-A75;A81-A82;ABC-ABC;AC1-AC5;AC7-AC8;ACD-ACD;AE2-AE3;AFA-AFF;B01-B01;B3C-B3C;B3F-B3F;B41-B44;B4D-B4D;B55-B56;B62-B63;B82-B82;BC0-BC0;BCD-BCD;C00-C00;C04-C04;C3C-C3C;C3E-C40;C46-C48;C4A-C4D;C55-C56;C62-C63;C81-C81;CBC-CBC;CBF-CBF;CC6-CC6;CCC-CCD;CE2-CE3;D00-D01;D3B-D3C;D41-D44;D4D-D4D;D62-D63;D81-D81;DCA-DCA;DD2-DD4;DD6-DD6;E31-E31;E34-E3A;E47-E4E;EB1-EB1;EB4-EBC;EC8-ECE;F18-F19;F35-F35;F37-F37;F39-F39;F71-F7E;F80-F84;F86-F87;F8D-F97;F99-FBC;FC6-FC6;102D-1030;1032-1037;1039-103A;103D-103E;1058-1059;105E-1060;1071-1074;1082-1082;1085-1086;108D-108D;109D-109D;135D-135F;1712-1714;1732-1733;1752-1753;1772-1773;17B4-17B5;17B7-17BD;17C6-17C6;17C9-17D3;17DD-17DD;180B-180D;180F-180F;1885-1886;18A9-18A9;1920-1922;1927-1928;1932-1932;1939-193B;1A17-1A18;1A1B-1A1B;1A56-1A56;1A58-1A5E;1A60-1A60;1A62-1A62;1A65-1A6C;1A73-1A7C;1A7F-1A7F;1AB0-1ACE;1B00-1B03;1B34-1B34;1B36-1B3A;1B3C-1B3C;1B42-1B42;1B6B-1B73;1B80-1B81;1BA2-1BA5;1BA8-1BA9;1BAB-1BAD;1BE6-1BE6;1BE8-1BE9;1BED-1BED;1BEF-1BF1;1C2C-1C33;1C36-1C37;1CD0-1CD2;1CD4-1CE0;1CE2-1CE8;1CED-1CED;1CF4-1CF4;1CF8-1CF9;1DC0-1DFF;20D0-20F0;2CEF-2CF1;2D7F-2D7F;2DE0-2DFF;302A-302D;3099-309A;A66F-A672;A674-A67D;A69E-A69F;A6F0-A6F1;A802-A802;A806-A806;A80B-A80B;A825-A826;A82C-A82C;A8C4-A8C5;A8E0-A8F1;A8FF-A8FF;A926-A92D;A947-A951;A980-A982;A9B3-A9B3;A9B6-A9B9;A9BC-A9BD;A9E5-A9E5;AA29-AA2E;AA31-AA32;AA35-AA36;AA43-AA43;AA4C-AA4C;AA7C-AA7C;AAB0-AAB0;AAB2-AAB4;AAB7-AAB8;AABE-AABF;AAC1-AAC1;AAEC-AAED;AAF6-AAF6;ABE5-ABE5;ABE8-ABE8;ABED-ABED;FB1E-FB1E;FE00-FE0F;FE20-FE2F;101FD-101FD;102E0-102E0;10376-1037A;10A01-10A03;10A05-10A06;10A0C-10A0F;10A38-10A3A;10A3F-10A3F;10AE5-10AE6;10D24-10D27;10EAB-10EAC;10EFD-10EFF;10F46-10F50;10F82-10F85;11001-11001;11038-11046;11070-11070;11073-11074;1107F-11081;110B3-110B6;110B9-110BA;110C2-110C2;11100-11102;11127-1112B;1112D-11134;11173-11173;11180-11181;111B6-111BE;111C9-111CC;111CF-111CF;1122F-11231;11234-11234;11236-11237;1123E-1123E;11241-11241;112DF-112DF;112E3-112EA;11300-11301;1133B-1133C;11340-11340;11366-1136C;11370-11374;11438-1143F;11442-11444;11446-11446;1145E-1145E;114B3-114B8;114BA-114BA;114BF-114C0;114C2-114C3;115B2-115B5;115BC-115BD;115BF-115C0;115DC-115DD;11633-1163A;1163D-1163D;1163F-11640;116AB-116AB;116AD-116AD;116B0-116B5;116B7-116B7;1171D-1171F;11722-11725;11727-1172B;1182F-11837;11839-1183A;1193B-1193C;1193E-1193E;11943-11943;119D4-119D7;119DA-119DB;119E0-119E0;11A01-11A0A;11A33-11A38;11A3B-11A3E;11A47-11A47;11A51-11A56;11A59-11A5B;11A8A-11A96;11A98-11A99;11C30-11C36;11C38-11C3D;11C3F-11C3F;11C92-11CA7;11CAA-11CB0;11CB2-11CB3;11CB5-11CB6;11D31-11D36;11D3A-11D3A;11D3C-11D3D;11D3F-11D45;11D47-11D47;11D90-11D91;11D95-11D95;11D97-11D97;11EF3-11EF4;11F00-11F01;11F36-11F3A;11F40-11F40;11F42-11F42;13440-13440;13447-13455;16AF0-16AF4;16B30-16B36;16F4F-16F4F;16F8F-16F92;16FE4-16FE4;1BC9D-1BC9E;1CF00-1CF2D;1CF30-1CF46;1D167-1D169;1D17B-1D182;1D185-1D18B;1D1AA-1D1AD;1D242-1D244;1DA00-1DA36;1DA3B-1DA6C;1DA75-1DA75;1DA84-1DA84;1DA9B-1DA9F;1DAA1-1DAAF;1E000-1E006;1E008-1E018;1E01B-1E021;1E023-1E024;1E026-1E02A;1E08F-1E08F;1E130-1E136;1E2AE-1E2AE;1E2EC-1E2EF;1E4EC-1E4EF;1E8D0-1E8D6;1E944-1E94A;E0100-E01EF"#;

const DATA_CHARS: &[u16] = &[
    0x262E, 0x271D, 0x262A, 0x2638, 0x2721, 0x262F, 0x2626, 0x26CE, 0x2648, 0x2649, 0x264A, 0x264B,
    0x264C, 0x264D, 0x264E, 0x264F, 0x2650, 0x2651, 0x2652, 0x2653, 0x269B, 0x2622, 0x2623, 0x2734,
    0x3299, 0x3297, 0x26D4, 0x274C, 0x2B55, 0x2668, 0x2757, 0x2755, 0x2753, 0x2754, 0x203C, 0x2049,
    0x269C, 0x303D, 0x26A0, 0x267B, 0x2747, 0x2733, 0x274E, 0x2705, 0x27BF, 0x24C2, 0x267F, 0x25B6,
    0x23F8, 0x23EF, 0x23F9, 0x23FA, 0x23ED, 0x23EE, 0x23E9, 0x23EA, 0x25C0, 0x23EB, 0x23EC, 0x27A1,
    0x2B05, 0x2B06, 0x2B07, 0x2197, 0x2198, 0x2199, 0x2196, 0x2195, 0x2194, 0x21AA, 0x21A9, 0x2934,
    0x2935, 0x2139, 0x3030, 0x27B0, 0x2714, 0x2795, 0x2796, 0x2797, 0x2716, 0x00A9, 0x00AE, 0x2122,
    0x2611, 0x26AA, 0x26AB, 0x25AA, 0x25AB, 0x2B1B, 0x2B1C, 0x25FC, 0x25FB, 0x25FE, 0x25FD, 0x2660,
    0x2663, 0x2665, 0x2666, 0x263A, 0x2639, 0x270A, 0x270C, 0x270B, 0x261D, 0x270D, 0x26D1, 0x2764,
    0x2763, 0x2615, 0x26BD, 0x26BE, 0x26F3, 0x26F7, 0x26F8, 0x26F9, 0x231A, 0x2328, 0x260E, 0x23F1,
    0x23F2, 0x23F0, 0x23F3, 0x231B, 0x2696, 0x2692, 0x26CF, 0x2699, 0x26D3, 0x2694, 0x2620, 0x26B0,
    0x26B1, 0x2697, 0x26F1, 0x2709, 0x2702, 0x2712, 0x270F, 0x2708, 0x26F5, 0x26F4, 0x2693, 0x26FD,
    0x26F2, 0x26F0, 0x26FA, 0x26EA, 0x26E9, 0x2618, 0x2B50, 0x2728, 0x2604, 0x2600, 0x26C5, 0x2601,
    0x26C8, 0x26A1, 0x2744, 0x2603, 0x26C4, 0x2602, 0x2614, 0x26A7, 0x23CF, 0x267E, 0x265F,
];

static RU_TRANSLIT: OnceLock<HashMap<u16, &'static str>> = OnceLock::new();
static TRANSLIT: OnceLock<HashMap<u16, &'static str>> = OnceLock::new();
static MARK_RANGES: OnceLock<Vec<(u32, u32)>> = OnceLock::new();

fn parse_u16_map(data: &'static str) -> HashMap<u16, &'static str> {
    data.split(';')
        .filter_map(|entry| {
            let (key, value) = entry.split_once('=')?;
            Some((u16::from_str_radix(key, 16).ok()?, value))
        })
        .collect()
}

fn ru_translit() -> &'static HashMap<u16, &'static str> {
    RU_TRANSLIT.get_or_init(|| parse_u16_map(RU_TRANSLIT_DATA))
}

fn translit() -> &'static HashMap<u16, &'static str> {
    TRANSLIT.get_or_init(|| {
        let mut map = parse_u16_map(TRANSLIT_DATA);
        // The complete LocaleController table has 488 entries, including the
        // two-unit `i\u{0307}` key that Java's per-char loop cannot reach.
        // Retain the remaining single-unit entry omitted from compact data.
        map.insert(0x1E4B, "n");
        map
    })
}

fn mark_ranges() -> &'static [(u32, u32)] {
    MARK_RANGES
        .get_or_init(|| {
            MARK_RANGES_DATA
                .split(';')
                .filter_map(|entry| {
                    let (start, end) = entry.split_once('-')?;
                    Some((
                        u32::from_str_radix(start, 16).ok()?,
                        u32::from_str_radix(end, 16).ok()?,
                    ))
                })
                .collect()
        })
        .as_slice()
}

fn is_unicode_mark(code_point: u32) -> bool {
    mark_ranges()
        .iter()
        .any(|&(start, end)| code_point >= start && code_point <= end)
}

fn lowercase_utf16(unit: u16) -> Vec<u16> {
    if (0xD800..=0xDFFF).contains(&unit) {
        return vec![unit];
    }
    let Some(ch) = char::from_u32(unit as u32) else {
        return vec![unit];
    };
    ch.to_lowercase()
        .collect::<String>()
        .encode_utf16()
        .collect()
}

fn map_translit(lower: &[u16], ru: bool) -> Option<&'static str> {
    // LocaleController contains this exact two-code-unit key for the lower
    // case expansion of U+0130.
    if lower == [0x0069, 0x0307] {
        return Some("i");
    }
    if lower.len() != 1 {
        return None;
    }
    translit().get(&lower[0]).copied().or_else(|| {
        if ru {
            ru_translit().get(&lower[0]).copied()
        } else {
            None
        }
    })
}

fn transliterate_utf16(source: &[u16], ru: bool, only_english: bool) -> Option<Vec<u16>> {
    let mut destination = Vec::with_capacity(source.len());
    for &unit in source {
        let lower = if only_english {
            lowercase_utf16(unit)
        } else {
            vec![unit]
        };
        let upper_case = only_english && lower.as_slice() != [unit];
        if let Some(mapped) = map_translit(&lower, ru) {
            if only_english && upper_case {
                let mapped_units: Vec<u16> = mapped.encode_utf16().collect();
                if let Some((&first, rest)) = mapped_units.split_first() {
                    destination.push(if (0x61..=0x7A).contains(&first) {
                        first - 0x20
                    } else {
                        first
                    });
                    destination.extend_from_slice(rest);
                }
            } else {
                destination.extend(mapped.encode_utf16());
            }
            continue;
        }
        if only_english {
            let first = *lower.first()?;
            // Preserve LocaleController's disjunction exactly.  In
            // particular, it rejects ordinary ASCII letters not found in a
            // transliteration table, while allowing the listed punctuation.
            let outside_ascii_alnum = (first < b'a' as u16 || first > b'z' as u16)
                || (first < b'0' as u16 || first > b'9' as u16);
            let allowed_punctuation =
                matches!(first, 0x20 | 0x27 | 0x2C | 0x2E | 0x26 | 0x2D | 0x2F);
            if outside_ascii_alnum && !allowed_punctuation {
                return None;
            }
            destination.extend(lower);
        } else {
            destination.push(unit);
        }
    }
    Some(destination)
}

fn code_point_at(units: &[u16], index: usize) -> (u32, usize) {
    let first = units[index];
    if (0xD800..=0xDBFF).contains(&first) && index + 1 < units.len() {
        let second = units[index + 1];
        if (0xDC00..=0xDFFF).contains(&second) {
            return (
                0x10000 + (((first as u32 - 0xD800) << 10) | (second as u32 - 0xDC00)),
                2,
            );
        }
    }
    (first as u32, 1)
}

fn is_direction_control(code_point: u32) -> bool {
    code_point == 0x061C
        || code_point == 0x200E
        || code_point == 0x200F
        || (0x202A..=0x202E).contains(&code_point)
        || (0x2066..=0x2069).contains(&code_point)
}

fn replacement_ranges(units: &[u16]) -> Vec<(usize, usize)> {
    if !units.iter().any(|&unit| unit >= 0x0300) {
        return Vec::new();
    }
    let mut ranges = Vec::new();
    let mut mark_start: Option<usize> = None;
    let mut mark_len = 0usize;
    let mut max_allowed = 4usize;
    let mut index = 0usize;
    while index < units.len() {
        let (code_point, char_count) = code_point_at(units, index);
        let allowed = if code_point >= 0x0300 && is_unicode_mark(code_point) {
            if (0x0300..=0x036F).contains(&code_point)
                || (0x1AB0..=0x1AFF).contains(&code_point)
                || (0x1DC0..=0x1DFF).contains(&code_point)
                || (0x20D0..=0x20FF).contains(&code_point)
                || (0xFE20..=0xFE2F).contains(&code_point)
            {
                2
            } else {
                4
            }
        } else {
            0
        };
        if allowed > 0 {
            if mark_start.is_none() {
                mark_start = Some(index);
                mark_len = 0;
                max_allowed = allowed;
            } else {
                max_allowed = max_allowed.min(allowed);
            }
            mark_len += 1;
        } else {
            if let Some(start) = mark_start {
                if mark_len > max_allowed {
                    ranges.push((start, index));
                }
            }
            mark_start = None;
            mark_len = 0;
            max_allowed = 4;
            if is_direction_control(code_point) {
                ranges.push((index, index + char_count));
            }
        }
        index += char_count;
    }
    if let Some(start) = mark_start {
        if mark_len > max_allowed {
            ranges.push((start, units.len()));
        }
    }
    ranges
}

fn scan_emojis(units: &[u16]) -> (Vec<(usize, usize, Vec<u16>)>, i32) {
    let mut buffer = 0i64;
    let mut start_index: Option<usize> = None;
    let mut start_length = 0usize;
    let mut previous_good_index = 0usize;
    let mut emoji_code = Vec::<u16>::with_capacity(16);
    let mut done_emoji = false;
    let mut only_live = true;
    let mut emoji_only = 0i32;
    let mut reset_start_index = false;
    let mut ranges = Vec::new();
    let length = units.len();
    let mut index = 0usize;

    while index < length {
        let c = units[index];
        let mut not_only_emoji = false;
        if (0xD83C..=0xD83E).contains(&c)
            || (buffer & !0xFFFF_FFFF_i64) == 0
                && (buffer & 0xFFFF) == 0xD83C
                && (0xDDE6..=0xDDFF).contains(&c)
        {
            if start_index.is_none() {
                start_index = Some(index);
            } else if reset_start_index {
                start_index = Some(index);
                start_length = 0;
                reset_start_index = false;
            }
            emoji_code.push(c);
            start_length += 1;
            buffer = buffer.wrapping_shl(16) | c as i64;
        } else if (!emoji_code.is_empty() && matches!(c, 0x2640 | 0x2642 | 0x2695))
            || (buffer > 0 && (c & 0xF000) == 0xD000)
        {
            emoji_code.push(c);
            start_length += 1;
            buffer = 0;
            done_emoji = true;
        } else if c == 0x20E3 {
            if index > 0 {
                let previous = units[previous_good_index];
                if (b'0' as u16..=b'9' as u16).contains(&previous)
                    || matches!(previous, 0x23 | 0x2A)
                {
                    start_index = Some(previous_good_index);
                    start_length = index - previous_good_index + 1;
                    emoji_code.push(previous);
                    emoji_code.push(c);
                    done_emoji = true;
                    reset_start_index = false;
                }
            }
        } else if (c == 0x00A9 || c == 0x00AE || (0x203C..=0x3299).contains(&c))
            && DATA_CHARS.contains(&c)
        {
            if start_index.is_none() {
                start_index = Some(index);
            } else if reset_start_index {
                start_index = Some(index);
                start_length = 0;
                reset_start_index = false;
            }
            start_length += 1;
            emoji_code.push(c);
            done_emoji = true;
        } else if start_index.is_some() {
            emoji_code.clear();
            start_index = None;
            start_length = 0;
            done_emoji = false;
            reset_start_index = false;
        } else if !matches!(c, 0xFE0F | 0x0A | 0x20 | 0x09) {
            not_only_emoji = true;
        }

        if done_emoji && index + 2 < length {
            let mut next = units[index + 1];
            if next == 0xD83C {
                next = units[index + 2];
                if (0xDFFB..=0xDFFF).contains(&next) {
                    emoji_code.extend_from_slice(&units[index + 1..=index + 2]);
                    start_length += 2;
                    index += 2;
                }
            } else if emoji_code.len() >= 2
                && emoji_code[0] == 0xD83C
                && emoji_code[1] == 0xDFF4
                && next == 0xDB40
            {
                index += 1;
                loop {
                    if index < length {
                        emoji_code.push(units[index]);
                    }
                    if index + 1 < length {
                        emoji_code.push(units[index + 1]);
                    }
                    start_length += 2;
                    index += 2;
                    if index >= length || units[index] != 0xDB40 {
                        index -= 1;
                        break;
                    }
                }
            }
        }

        previous_good_index = index;
        let previous_char = c;
        for pass in 0..3 {
            if index + 1 >= length {
                continue;
            }
            let following = units[index + 1];
            if pass == 1 {
                if following == 0x200D && !emoji_code.is_empty() {
                    not_only_emoji = false;
                    emoji_code.push(following);
                    index += 1;
                    start_length += 1;
                    done_emoji = false;
                }
            } else if previous_char == b'*' as u16
                || previous_char == b'#' as u16
                || (b'0' as u16..=b'9' as u16).contains(&previous_char)
            {
                if (0xFE00..=0xFE0F).contains(&following) {
                    start_index = Some(previous_good_index);
                    reset_start_index = true;
                    index += 1;
                    start_length += 1;
                    if !done_emoji {
                        done_emoji = index + 1 >= length;
                    }
                }
            } else if start_index.is_some() && (0xFE00..=0xFE0F).contains(&following) {
                index += 1;
                start_length += 1;
                if !done_emoji {
                    done_emoji = index + 1 >= length;
                }
            }
        }

        if not_only_emoji && only_live {
            emoji_only = 0;
            only_live = false;
        }
        if done_emoji && index + 2 < length && units[index + 1] == 0xD83C {
            let next = units[index + 2];
            if (0xDFFB..=0xDFFF).contains(&next) {
                emoji_code.extend_from_slice(&units[index + 1..=index + 2]);
                start_length += 2;
                index += 2;
            }
        }
        if done_emoji {
            if only_live {
                emoji_only += 1;
            }
            if let Some(start) = start_index {
                if start
                    .checked_add(start_length)
                    .is_some_and(|end| end <= length)
                {
                    ranges.push((start, start + start_length, std::mem::take(&mut emoji_code)));
                }
            }
            start_length = 0;
            start_index = None;
            emoji_code.clear();
            done_emoji = false;
            reset_start_index = false;
        }
        index += 1;
    }
    if !emoji_code.is_empty() {
        only_live = false;
    }
    (ranges, if only_live { emoji_only } else { -1 })
}

fn read_char_array(env: &JNIEnv<'_>, source: &JCharArray<'_>) -> Option<Vec<u16>> {
    if source.is_null() {
        return None;
    }
    let length = env.get_array_length(source).ok()?;
    if length < 0 {
        return None;
    }
    let mut units = vec![0u16; length as usize];
    env.get_char_array_region(source, 0, &mut units).ok()?;
    Some(units)
}

fn new_char_array(env: JNIEnv<'_>, units: &[u16]) -> jcharArray {
    if units.len() > jint::MAX as usize {
        return ptr::null_mut();
    }
    let Ok(array) = env.new_char_array(units.len() as jint) else {
        return ptr::null_mut();
    };
    if env.set_char_array_region(&array, 0, units).is_err() {
        return ptr::null_mut();
    }
    array.into_raw()
}

fn new_int_array(env: JNIEnv<'_>, values: &[i32]) -> jintArray {
    if values.len() > jint::MAX as usize {
        return ptr::null_mut();
    }
    let Ok(array) = env.new_int_array(values.len() as jint) else {
        return ptr::null_mut();
    };
    if env.set_int_array_region(&array, 0, values).is_err() {
        return ptr::null_mut();
    }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustUnicodeStage_nativeTransliterate(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    source: JCharArray<'_>,
    ru: jni::sys::jboolean,
    only_english: jni::sys::jboolean,
) -> jcharArray {
    let Some(source) = read_char_array(&env, &source) else {
        return ptr::null_mut();
    };
    let result = transliterate_utf16(&source, ru != 0, only_english != 0);
    let mut encoded = Vec::with_capacity(result.as_ref().map_or(1, |value| value.len() + 1));
    match result {
        Some(value) => {
            encoded.push(1);
            encoded.extend(value);
        }
        None => encoded.push(0),
    }
    new_char_array(env, &encoded)
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustUnicodeStage_nativeParseEmojis(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    source: JCharArray<'_>,
) -> jintArray {
    let Some(source) = read_char_array(&env, &source) else {
        return ptr::null_mut();
    };
    let (ranges, emoji_only) = scan_emojis(&source);
    // Header: counter delta (-1 resets it), span count. Each record is
    // start, end, code length, then the exact UTF-16 units Java appended.
    let size = ranges.iter().try_fold(2usize, |size, (_, _, code)| {
        size.checked_add(3)?.checked_add(code.len())
    });
    let Some(size) = size.filter(|&n| n <= jint::MAX as usize) else {
        return ptr::null_mut();
    };
    let mut encoded = Vec::with_capacity(size);
    encoded.push(emoji_only);
    encoded.push(ranges.len() as jint);
    for (start, end, code) in ranges {
        encoded.extend([start as jint, end as jint, code.len() as jint]);
        encoded.extend(code.into_iter().map(jint::from));
    }
    new_int_array(env, &encoded)
}

#[no_mangle]
pub extern "system" fn Java_me_s0nd3r_rustgram_core_RustUnicodeStage_nativeFindZalgoRanges(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    source: JCharArray<'_>,
) -> jintArray {
    let Some(source) = read_char_array(&env, &source) else {
        return ptr::null_mut();
    };
    let ranges = replacement_ranges(&source);
    let Some(value_count) = ranges.len().checked_mul(2) else {
        return ptr::null_mut();
    };
    if value_count > jint::MAX as usize {
        return ptr::null_mut();
    }
    let mut encoded = Vec::with_capacity(value_count);
    for (start, end) in ranges {
        let Ok(start) = i32::try_from(start) else {
            return ptr::null_mut();
        };
        let Ok(end) = i32::try_from(end) else {
            return ptr::null_mut();
        };
        encoded.push(start);
        encoded.push(end);
    }
    new_int_array(env, &encoded)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn units(text: &str) -> Vec<u16> {
        text.encode_utf16().collect()
    }

    #[test]
    fn transliteration_keeps_locale_controller_russian_table() {
        for (source, ru, expected) in [
            ("йхщ", true, "ihsch"),
            ("ЙХЩ", true, "ЙХЩ"),
            ("ёъюя", true, "yoyuya"),
            ("😀", true, "😀"),
            ("ćǹƙ", false, "cnk"),
        ] {
            assert_eq!(
                transliterate_utf16(&units(source), ru, false),
                Some(units(expected))
            );
        }
        assert_eq!(
            transliterate_utf16(&units("ЙХЩ"), true, true),
            Some(units("IHSch"))
        );
        assert_eq!(transliterate_utf16(&units("😀"), true, true), None);
        assert_eq!(transliterate_utf16(&units("й!"), true, true), None);
        assert_eq!(
            transliterate_utf16(&units("İ"), true, true),
            Some(units("I"))
        );
        assert_eq!(translit().len(), 487);
        assert_eq!(ru_translit().len(), 33);
    }

    #[test]
    fn emoji_ranges_are_utf16_and_cover_sequences() {
        let source = units("a👍🏽 b👨‍👩‍👧‍👦 c🇺🇸 d1️⃣");
        let (ranges, only) = scan_emojis(&source);
        assert_eq!(only, -1);
        assert_eq!(ranges.len(), 4);
        assert_eq!(&source[ranges[0].0..ranges[0].1], &units("👍🏽"));
        assert_eq!(&source[ranges[1].0..ranges[1].1], &units("👨‍👩‍👧‍👦"));
        assert_eq!(&source[ranges[2].0..ranges[2].1], &units("🇺🇸"));
        assert_eq!(&source[ranges[3].0..ranges[3].1], &units("1️⃣"));
        assert_eq!(ranges[0].2, units("👍🏽"));
        assert_eq!(ranges[1].2, units("👨‍👩‍👧‍👦"));
        assert_eq!(ranges[2].2, units("🇺🇸"));
        assert_eq!(ranges[3].2, units("1\u{20e3}"));
    }

    #[test]
    fn emoji_only_matches_java_counter_contract() {
        let (ranges, only) = scan_emojis(&units("  👍\n"));
        assert_eq!(ranges.len(), 1);
        assert_eq!(only, 1);
        let (_, not_only) = scan_emojis(&units("👍 text"));
        assert_eq!(not_only, -1);
    }

    #[test]
    fn zalgo_ranges_preserve_utf16_lengths_and_direction_controls() {
        let source = units("A\u{0301}\u{0302}\u{0303}B\u{200F}C");
        assert_eq!(replacement_ranges(&source), vec![(1, 4), (5, 6)]);
        assert!(replacement_ranges(&units("न\u{093C}\u{093E}")).is_empty());
    }
}
