package com.yingjing.pfa.di

import com.yingjing.pfa.data.remote.CommodityRemote
import com.yingjing.pfa.data.remote.CapexRemote
import com.yingjing.pfa.data.remote.CapexSnapshotRemote
import com.yingjing.pfa.data.remote.CryptoQuoteRemote
import com.yingjing.pfa.data.ai.AiRemote
import com.yingjing.pfa.data.ai.OpenAiCompatRemote
import com.yingjing.pfa.data.remote.DefaultCapexRemote
import com.yingjing.pfa.data.remote.DefaultCapexSnapshotRemote
import com.yingjing.pfa.data.remote.DefaultMacroSeriesRemote
import com.yingjing.pfa.data.remote.DefaultMarketSeriesRemote
import com.yingjing.pfa.data.remote.EastmoneyFundNavRemote
import com.yingjing.pfa.data.remote.EastmoneyHousePriceRemote
import com.yingjing.pfa.data.remote.EastmoneyIpoRemote
import com.yingjing.pfa.data.remote.FallbackCryptoRemote
import com.yingjing.pfa.data.remote.FallbackNewsRemote
import com.yingjing.pfa.data.remote.FxRemote
import com.yingjing.pfa.data.remote.FundQuoteRemote
import com.yingjing.pfa.data.remote.HousePriceRemote
import com.yingjing.pfa.data.remote.IpoRemote
import com.yingjing.pfa.data.remote.MarketIndexRemote
import com.yingjing.pfa.data.remote.MacroSeriesRemote
import com.yingjing.pfa.data.remote.MarketSeriesRemote
import com.yingjing.pfa.data.remote.NewsRemote
import com.yingjing.pfa.data.remote.SinaFxRemote
import com.yingjing.pfa.data.remote.SinaCommodityRemote
import com.yingjing.pfa.data.remote.SinaMarketIndexRemote
import com.yingjing.pfa.data.remote.SinaStockRemote
import com.yingjing.pfa.data.remote.StockQuoteRemote
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RemoteModule {
    @Binds
    @Singleton
    abstract fun bindStockQuoteRemote(impl: SinaStockRemote): StockQuoteRemote

    @Binds
    @Singleton
    abstract fun bindCryptoQuoteRemote(impl: FallbackCryptoRemote): CryptoQuoteRemote

    @Binds
    @Singleton
    abstract fun bindFxRemote(impl: SinaFxRemote): FxRemote

    @Binds
    @Singleton
    abstract fun bindMarketIndexRemote(impl: SinaMarketIndexRemote): MarketIndexRemote

    @Binds
    @Singleton
    abstract fun bindCommodityRemote(impl: SinaCommodityRemote): CommodityRemote

    @Binds
    @Singleton
    abstract fun bindIpoRemote(impl: EastmoneyIpoRemote): IpoRemote

    @Binds
    @Singleton
    abstract fun bindNewsRemote(impl: FallbackNewsRemote): NewsRemote

    @Binds
    @Singleton
    abstract fun bindHousePriceRemote(impl: EastmoneyHousePriceRemote): HousePriceRemote

    @Binds
    @Singleton
    abstract fun bindFundQuoteRemote(impl: EastmoneyFundNavRemote): FundQuoteRemote

    @Binds
    @Singleton
    abstract fun bindAiRemote(impl: OpenAiCompatRemote): AiRemote

    @Binds
    @Singleton
    abstract fun bindMarketSeriesRemote(impl: DefaultMarketSeriesRemote): MarketSeriesRemote

    @Binds
    @Singleton
    abstract fun bindMacroSeriesRemote(impl: DefaultMacroSeriesRemote): MacroSeriesRemote

    @Binds
    @Singleton
    abstract fun bindCapexRemote(impl: DefaultCapexRemote): CapexRemote

    @Binds
    @Singleton
    abstract fun bindCapexSnapshotRemote(impl: DefaultCapexSnapshotRemote): CapexSnapshotRemote
}
