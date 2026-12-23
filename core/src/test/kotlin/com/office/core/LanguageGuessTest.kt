package com.office.core

import com.office.core.util.LanguageGuess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageGuessTest {

    private val samples = mapOf(
        "en" to "This agreement is made between the client and the provider named below. The work starts on the first of March and ends when both of them agree.",
        "tr" to "Bu sözleşme aşağıda adı geçen müşteri ile hizmet sağlayıcı arasında yapılmıştır. İş mart ayında başlar ve iki tarafın kabul etmesi ile biter.",
        "de" to "Dieser Vertrag wird zwischen dem Kunden und dem Anbieter geschlossen. Die Arbeit beginnt im März und endet, wenn beide zufrieden sind.",
        "fr" to "Ce contrat est conclu entre le client et le prestataire. Les travaux commencent en mars et se terminent dans les délais prévus par la loi.",
        "es" to "Este contrato se celebra entre el cliente y el proveedor. El trabajo empieza en marzo y termina cuando los dos están de acuerdo con las condiciones.",
        "it" to "Questo contratto è stipulato tra il cliente e il fornitore. Il lavoro inizia a marzo e termina quando le parti sono d'accordo con il risultato della prova.",
        "pt" to "Este contrato é celebrado entre o cliente e o fornecedor. O trabalho começa em março e termina quando as partes não têm mais dúvidas.",
        "id" to "Perjanjian ini dibuat antara klien dan penyedia yang disebutkan di bawah ini. Pekerjaan dimulai pada bulan Maret dan tidak akan berakhir dalam satu tahun.",
        "vi" to "Hợp đồng này được ký giữa khách hàng và nhà cung cấp. Công việc bắt đầu vào tháng ba và kết thúc khi hai bên đồng ý.",
        "sw" to "Mkataba huu ni kati ya mteja na mtoa huduma. Kazi itaanza katika mwezi wa tatu na itaisha kwa makubaliano ya watu wa pande zote.",
        "fil" to "Ang kasunduang ito ay para sa kliyente at sa mga tagapagbigay ng serbisyo. Hindi ito matatapos kung walang pahintulot ang dalawa.",
        "pl" to "Umowa zostaje zawarta między klientem a wykonawcą. Praca zaczyna się w marcu i nie kończy się, dopóki obie strony się nie zgodzą.",
        "ru" to "Настоящий договор заключён между заказчиком и исполнителем. Работа начинается в марте, и это важно.",
        "uk" to "Цей договір укладено між замовником і виконавцем. Його умови є чинними.",
        "ar" to "أبرم هذا العقد بين العميل ومقدم الخدمة المذكورين أدناه.",
        "fa" to "این قرارداد بین مشتری و پیمانکار بسته شده است و چند بند دارد.",
        "ur" to "یہ معاہدہ گاہک اور فراہم کنندہ کے درمیان ہے۔ کام مارچ میں شروع ہوتا ہے۔",
        "hi" to "यह समझौता ग्राहक और प्रदाता के बीच किया गया है।",
        "mr" to "हा करार ग्राहक आणि पुरवठादार यांच्यात आहे.",
        "ja" to "本契約は、下記の顧客と提供者との間で締結されます。作業は三月に始まります。",
        "zh" to "本合同由以下客户与服务提供商签订。工作于三月开始。",
        "ko" to "이 계약은 고객과 제공자 사이에 체결됩니다.",
        "el" to "Η σύμβαση αυτή συνάπτεται μεταξύ του πελάτη και του παρόχου.",
    )

    @Test
    fun tellsLanguagesApart() {
        for ((code, text) in samples) assertEquals(text, code, LanguageGuess.of(text))
    }

    @Test
    fun saysNothingWhenThereIsTooLittle() {
        for (text in listOf("", "4711 / 12", "Total: 14.50", "INKWELL GmbH", "Invoice")) assertNull(text, LanguageGuess.of(text))
    }

    @Test
    fun namesOfAnotherScriptDoNotCount() {
        assertEquals("tr", LanguageGuess.of(samples.getValue("tr") + " (Αθήνα, Москва)"))
        assertEquals("en", LanguageGuess.of("The word 東京 is written with two signs and it is the name of a city in Japan that you have heard of."))
    }
}
